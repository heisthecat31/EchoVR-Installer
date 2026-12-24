package com.echovr.installer.core;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Reading an APK entry by entry with its compressed bytes as they are, and writing one with aligned entries.
 * java.util.zip can do neither: copying the ~560 files the patch leaves alone would mean recompressing them all.
 */
public final class ApkZip {
    static final int STORED = 0, DEFLATED = 8;
    private static final int LOCAL = 0x04034b50, CENTRAL = 0x02014b50, END = 0x06054b50;
    private static final int ALIGNMENT_EXTRA = 0xd935; // what zipalign and apksig use to pad
    private static final int FLAG_UTF8 = 0x800, FLAG_ENCRYPTED = 1;
    /** 16 KiB, the largest page size Android has: libraries can be mapped straight from the APK. */
    public static final int LIBRARY_ALIGNMENT = 16384;

    private ApkZip() {}

    public static class Entry {
        public String name;
        byte[] rawName;
        int flags, method, time, date, externalAttributes;
        long crc, compressedSize, size, headerOffset, dataOffset;

        public boolean isStored() {
            return method == STORED;
        }

        public long dataOffset() {
            return dataOffset;
        }

        public long size() {
            return size;
        }
    }

    /** What stored data must start at a multiple of. Compressed data has no such need. */
    public static int alignment(Entry e) {
        if (!e.isStored() || e.name.endsWith("/")) return 1;
        return e.name.endsWith(".so") ? LIBRARY_ALIGNMENT : 4;
    }

    public static class Reader implements Closeable {
        private final RandomAccessFile file;
        public final List<Entry> entries = new ArrayList<>();

        public Reader(File apk) throws IOException {
            file = new RandomAccessFile(apk, "r");
            boolean ok = false;
            try {
                readDirectory();
                ok = true;
            } finally {
                if (!ok) file.close();
            }
        }

        private void readDirectory() throws IOException {
            long length = file.length();
            ByteBuffer tail = read(Math.max(0, length - 65557), (int) Math.min(length, 65557));
            int end = tail.limit() - 22;
            while (end >= 0 && !(tail.getInt(end) == END && (tail.getShort(end + 20) & 0xffff) == tail.limit() - end - 22)) end--;
            if (end < 0) throw broken();
            int count = tail.getShort(end + 10) & 0xffff;
            long size = tail.getInt(end + 12) & 0xffffffffL, offset = tail.getInt(end + 16) & 0xffffffffL;
            if (count == 0xffff || offset + size > length || size > 64 * 1024 * 1024) throw broken();

            ByteBuffer dir = read(offset, (int) size);
            Set<String> names = new HashSet<>();
            int at = 0;
            for (int i = 0; i < count; i++) {
                if (at + 46 > dir.limit() || dir.getInt(at) != CENTRAL) throw broken();
                Entry e = new Entry();
                e.flags = dir.getShort(at + 8) & 0xffff;
                e.method = dir.getShort(at + 10) & 0xffff;
                e.time = dir.getShort(at + 12) & 0xffff;
                e.date = dir.getShort(at + 14) & 0xffff;
                e.crc = dir.getInt(at + 16) & 0xffffffffL;
                e.compressedSize = dir.getInt(at + 20) & 0xffffffffL;
                e.size = dir.getInt(at + 24) & 0xffffffffL;
                int nameLength = dir.getShort(at + 28) & 0xffff;
                int next = at + 46 + nameLength + (dir.getShort(at + 30) & 0xffff) + (dir.getShort(at + 32) & 0xffff);
                e.externalAttributes = dir.getInt(at + 38);
                e.headerOffset = dir.getInt(at + 42) & 0xffffffffL;
                if (next > dir.limit()) throw broken();
                e.rawName = new byte[nameLength];
                System.arraycopy(dir.array(), at + 46, e.rawName, 0, nameLength);
                e.name = new String(e.rawName, StandardCharsets.UTF_8);
                at = next;

                if ((e.flags & FLAG_ENCRYPTED) != 0 || (e.method != STORED && e.method != DEFLATED)
                        || (e.method == STORED && e.size != e.compressedSize) || !names.add(e.name)) throw broken();
                ByteBuffer local = read(e.headerOffset, 30);
                if (local.getInt(0) != LOCAL) throw broken();
                e.dataOffset = e.headerOffset + 30 + (local.getShort(26) & 0xffff) + (local.getShort(28) & 0xffff);
                if (e.dataOffset + e.compressedSize > offset) throw broken();
                entries.add(e);
            }
        }

        private ByteBuffer read(long offset, int size) throws IOException {
            if (offset + size > file.length()) throw broken();
            byte[] data = new byte[size];
            file.seek(offset);
            file.readFully(data);
            return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        }

        /** The entry's bytes as they are in the file. Read one entry at a time. */
        InputStream openRaw(Entry e) {
            return new InputStream() {
                private long position = e.dataOffset, left = e.compressedSize;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (len == 0) return 0;
                    if (left == 0) return -1;
                    file.seek(position);
                    int n = file.read(b, off, (int) Math.min(len, left));
                    if (n < 0) throw new EOFException();
                    position += n;
                    left -= n;
                    return n;
                }
            };
        }

        /** The entry's content. */
        public InputStream open(Entry e) {
            InputStream raw = openRaw(e);
            if (e.method == STORED) return raw;
            Inflater inflater = new Inflater(true);
            return new InflaterInputStream(raw, inflater, 65536) {
                private boolean closed;

                @Override
                public void close() throws IOException {
                    if (!closed) inflater.end();
                    closed = true;
                    super.close();
                }
            };
        }

        @Override
        public void close() throws IOException {
            file.close();
        }

        private static InstallException broken() {
            return new InstallException("The game's APK couldn't be read. Clear the cache and try again.");
        }
    }

    public static class Writer implements Closeable {
        private final RandomAccessFile file;
        private final List<Entry> written = new ArrayList<>();
        private final byte[] buffer = new byte[65536];
        private final byte[] deflated = new byte[65536];
        private int buffered;
        private long position;

        // The entry being written
        private Entry current;
        private Deflater deflater;
        private final CRC32 crc = new CRC32();

        public Writer(File out) throws IOException {
            file = new RandomAccessFile(out, "rw");
            file.setLength(0);
        }

        /** Copies an entry without unpacking it. */
        void copy(Reader from, Entry source, CancelToken token) throws IOException {
            Entry e = new Entry();
            e.name = source.name;
            e.rawName = source.rawName;
            e.flags = source.flags;
            e.method = source.method;
            e.time = source.time;
            e.date = source.date;
            e.externalAttributes = source.externalAttributes;
            e.crc = source.crc;
            e.size = source.size;
            e.compressedSize = source.compressedSize;
            header(e);
            byte[] chunk = new byte[65536];
            InputStream in = from.openRaw(source);
            int n;
            while ((n = in.read(chunk)) != -1) {
                token.check();
                raw(chunk, n);
            }
            written.add(e);
        }

        /** Starts an entry whose content comes through write(). Its date and mode come from like, if given. */
        void begin(String name, int method, Entry like) throws IOException {
            current = new Entry();
            current.name = name;
            current.rawName = name.getBytes(StandardCharsets.UTF_8);
            current.flags = like != null ? like.flags : FLAG_UTF8;
            current.method = method;
            current.time = like != null ? like.time : 0;
            current.date = like != null ? like.date : (2026 - 1980) << 9 | 1 << 5 | 1;
            current.externalAttributes = like != null ? like.externalAttributes : 0;
            crc.reset();
            if (method == DEFLATED) deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
            header(current);
        }

        void write(byte[] data, int length) throws IOException {
            crc.update(data, 0, length);
            current.size += length;
            if (deflater == null) {
                raw(data, length);
                return;
            }
            deflater.setInput(data, 0, length);
            while (!deflater.needsInput()) drain();
        }

        void end() throws IOException {
            if (deflater != null) {
                deflater.finish();
                while (!deflater.finished()) drain();
                deflater.end();
                deflater = null;
            }
            current.crc = crc.getValue();
            current.compressedSize = position - current.dataOffset;
            // Sizes and checksum are known only now: go back and fill them in
            flush();
            ByteBuffer b = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt((int) current.crc).putInt((int) current.compressedSize).putInt((int) current.size);
            file.seek(current.headerOffset + 14);
            file.write(b.array());
            file.seek(position);
            written.add(current);
            current = null;
        }

        private void drain() throws IOException {
            int n = deflater.deflate(deflated);
            if (n > 0) raw(deflated, n);
        }

        private void header(Entry e) throws IOException {
            e.flags &= FLAG_UTF8; // sizes are in the header, so there is no data descriptor
            e.headerOffset = position;
            long data = position + 30 + e.rawName.length;
            int alignment = alignment(e), extra = 0;
            if (data % alignment != 0) {
                // The field has 6 bytes before its padding
                extra = 6 + (int) ((alignment - (data + 6) % alignment) % alignment);
            }
            ByteBuffer b = ByteBuffer.allocate(30 + e.rawName.length + extra).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(LOCAL).putShort((short) 20).putShort((short) e.flags).putShort((short) e.method);
            b.putShort((short) e.time).putShort((short) e.date);
            b.putInt((int) e.crc).putInt((int) e.compressedSize).putInt((int) e.size);
            b.putShort((short) e.rawName.length).putShort((short) extra).put(e.rawName);
            if (extra > 0) b.putShort((short) ALIGNMENT_EXTRA).putShort((short) (extra - 4)).putShort((short) alignment);
            raw(b.array(), b.capacity());
            e.dataOffset = position;
        }

        private void raw(byte[] data, int length) throws IOException {
            if (length > buffer.length - buffered) flush();
            if (length > buffer.length) {
                file.write(data, 0, length);
            } else {
                System.arraycopy(data, 0, buffer, buffered, length);
                buffered += length;
            }
            position += length;
        }

        private void flush() throws IOException {
            file.write(buffer, 0, buffered);
            buffered = 0;
        }

        /** Writes the directory. Without this call the file is no APK. */
        public void finish() throws IOException {
            long start = position;
            for (Entry e : written) {
                ByteBuffer b = ByteBuffer.allocate(46 + e.rawName.length).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(CENTRAL).putShort((short) 20).putShort((short) 20);
                b.putShort((short) e.flags).putShort((short) e.method).putShort((short) e.time).putShort((short) e.date);
                b.putInt((int) e.crc).putInt((int) e.compressedSize).putInt((int) e.size);
                b.putShort((short) e.rawName.length).putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 0);
                b.putInt(e.externalAttributes).putInt((int) e.headerOffset).put(e.rawName);
                raw(b.array(), b.capacity());
            }
            long size = position - start;
            if (position > 0x7fffffffL || written.size() >= 0xffff) throw new InstallException("The patched game is too big.");
            ByteBuffer b = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
            b.putInt(END).putShort((short) 0).putShort((short) 0).putShort((short) written.size()).putShort((short) written.size());
            b.putInt((int) size).putInt((int) start).putShort((short) 0);
            raw(b.array(), b.capacity());
            flush();
            file.getFD().sync();
        }

        @Override
        public void close() throws IOException {
            if (deflater != null) deflater.end();
            deflater = null;
            file.close();
        }
    }
}
