package com.echovr.installer.core;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Adds uses-permission and uses-feature elements to a compiled AndroidManifest.xml. New strings go to the end of the
 * string pool, so no index that is already in the file changes; new elements go right before &lt;application&gt;.
 */
public final class BinaryManifest {
    private static final int XML = 0x0003, STRING_POOL = 0x0001, RESOURCE_MAP = 0x0180;
    private static final int START_TAG = 0x0102, END_TAG = 0x0103;
    private static final int UTF8 = 1 << 8, SORTED = 1;
    private static final int TYPE_STRING = 0x03, TYPE_BOOLEAN = 0x12;
    private static final int ATTR_NAME = 0x01010003, ATTR_REQUIRED = 0x0101028e;
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";

    private final byte[] xml;
    private final ByteBuffer in;
    private final List<String> strings = new ArrayList<>();
    private final List<String> added = new ArrayList<>();
    private int[] resourceIds = new int[0];

    private BinaryManifest(byte[] xml) {
        this.xml = xml;
        this.in = ByteBuffer.wrap(xml).order(ByteOrder.LITTLE_ENDIAN);
    }

    public static byte[] add(byte[] xml, List<String> permissions, List<PatchKit.Feature> features) throws InstallException {
        try {
            return new BinaryManifest(xml).edit(permissions, features);
        } catch (IndexOutOfBoundsException | IllegalArgumentException | java.nio.BufferUnderflowException e) {
            throw new InstallException("The game's manifest couldn't be read. Nothing was changed.", e);
        }
    }

    private byte[] edit(List<String> permissions, List<PatchKit.Feature> features) throws InstallException {
        if (u16(0) != XML || in.getInt(4) != xml.length) throw broken("not a compiled manifest");
        int pool = u16(2);
        if (u16(pool) != STRING_POOL) throw broken("no string pool");
        int poolSize = in.getInt(pool + 4);
        readStrings(pool);

        // Where <application> starts, and which permissions and features are there already
        int application = -1;
        Set<String> have = new HashSet<>();
        for (int at = pool + poolSize, size; at < xml.length; at += size) {
            size = in.getInt(at + 4);
            if (size < 8 || size > xml.length - at) throw broken("bad chunk");
            int type = u16(at);
            if (type == RESOURCE_MAP) {
                resourceIds = new int[(size - u16(at + 2)) / 4];
                for (int i = 0; i < resourceIds.length; i++) resourceIds[i] = in.getInt(at + u16(at + 2) + i * 4);
            } else if (type == START_TAG) {
                String tag = strings.get(in.getInt(at + 20));
                if (tag.equals("application")) {
                    if (application >= 0) throw broken("two applications");
                    application = at;
                } else if (tag.equals("uses-permission") || tag.equals("uses-feature")) {
                    String name = nameOf(at);
                    if (name != null) have.add(tag + " " + name);
                }
            }
        }
        if (application < 0) throw broken("no application");

        ByteArrayOutputStream elements = new ByteArrayOutputStream();
        int line = in.getInt(application + 8);
        for (String p : permissions) {
            if (!have.add("uses-permission " + p)) continue;
            element(elements, line, "uses-permission", new int[][] {
                    {attribute(ATTR_NAME, "name"), index(p), TYPE_STRING, index(p)}});
        }
        for (PatchKit.Feature f : features) {
            if (!have.add("uses-feature " + f.name)) continue;
            element(elements, line, "uses-feature", new int[][] {
                    {attribute(ATTR_NAME, "name"), index(f.name), TYPE_STRING, index(f.name)},
                    {attribute(ATTR_REQUIRED, "required"), -1, TYPE_BOOLEAN, f.required ? -1 : 0}});
        }
        if (elements.size() == 0) return xml;

        byte[] newPool = growPool(pool, poolSize);
        int total = xml.length - poolSize + newPool.length + elements.size();
        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.put(xml, 0, pool).put(newPool);
        out.put(xml, pool + poolSize, application - pool - poolSize);
        out.put(elements.toByteArray());
        out.put(xml, application, xml.length - application);
        out.putInt(4, total);
        return out.array();
    }

    private String nameOf(int startTag) {
        int attributes = startTag + 16 + u16(startTag + 24), size = u16(startTag + 26), count = u16(startTag + 28);
        for (int i = 0; i < count; i++) {
            int at = attributes + i * size, name = in.getInt(at + 4);
            if (name >= 0 && name < resourceIds.length && resourceIds[name] == ATTR_NAME && (xml[at + 15] & 255) == TYPE_STRING) {
                return strings.get(in.getInt(at + 16));
            }
        }
        return null;
    }

    /** An attribute is found by its resource id, which the pool can only give to strings at its start: no adding one. */
    private int attribute(int resourceId, String label) throws InstallException {
        for (int i = 0; i < resourceIds.length; i++) if (resourceIds[i] == resourceId) return i;
        throw broken("no attribute " + label);
    }

    private int index(String s) {
        int i = strings.indexOf(s);
        if (i >= 0) return i;
        strings.add(s);
        added.add(s);
        return strings.size() - 1;
    }

    private void element(ByteArrayOutputStream to, int line, String tag, int[][] attributes) throws InstallException {
        int android = strings.indexOf(ANDROID);
        if (android < 0) throw broken("no android namespace");
        int start = 36 + attributes.length * 20;
        ByteBuffer b = ByteBuffer.allocate(start + 24).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) START_TAG).putShort((short) 16).putInt(start).putInt(line).putInt(-1);
        b.putInt(-1).putInt(index(tag));
        b.putShort((short) 20).putShort((short) 20).putShort((short) attributes.length);
        b.putShort((short) 0).putShort((short) 0).putShort((short) 0);
        for (int[] a : attributes) {
            b.putInt(android).putInt(a[0]).putInt(a[1]);
            b.putShort((short) 8).put((byte) 0).put((byte) a[2]).putInt(a[3]);
        }
        b.putShort((short) END_TAG).putShort((short) 16).putInt(24).putInt(line).putInt(-1);
        b.putInt(-1).putInt(index(tag));
        to.write(b.array(), 0, b.capacity());
    }

    private void readStrings(int pool) throws InstallException {
        int count = in.getInt(pool + 8), start = pool + in.getInt(pool + 20);
        boolean utf8 = (in.getInt(pool + 16) & UTF8) != 0;
        if (count < 0 || count > xml.length / 4) throw broken("bad string pool");
        for (int i = 0; i < count; i++) {
            int at = start + in.getInt(pool + u16(pool + 2) + i * 4);
            if (utf8) {
                at += (xml[at] & 0x80) != 0 ? 2 : 1; // length in characters
                int length = xml[at++] & 255;
                if ((length & 0x80) != 0) length = (length & 0x7f) << 8 | xml[at++] & 255;
                strings.add(new String(xml, at, length, StandardCharsets.UTF_8));
            } else {
                int length = u16(at);
                at += 2;
                if ((length & 0x8000) != 0) {
                    length = (length & 0x7fff) << 16 | u16(at);
                    at += 2;
                }
                strings.add(new String(xml, at, length * 2, StandardCharsets.UTF_16LE));
            }
        }
    }

    private byte[] growPool(int pool, int poolSize) {
        int header = u16(pool + 2), count = in.getInt(pool + 8), styles = in.getInt(pool + 12), flags = in.getInt(pool + 16);
        int stringsStart = in.getInt(pool + 20), stylesStart = in.getInt(pool + 24);
        int stringsEnd = styles > 0 ? stylesStart : poolSize;

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        data.write(xml, pool + stringsStart, stringsEnd - stringsStart);
        int[] offsets = new int[added.size()];
        for (int i = 0; i < offsets.length; i++) {
            offsets[i] = data.size();
            String s = added.get(i); // ASCII, at most 200 characters (PatchKit.manifestName)
            boolean utf8 = (flags & UTF8) != 0;
            byte[] text = s.getBytes(utf8 ? StandardCharsets.UTF_8 : StandardCharsets.UTF_16LE);
            for (int k = 0; k < (utf8 ? 2 : 1); k++) {
                if (!utf8) {
                    data.write(s.length());
                    data.write(0);
                } else if (text.length > 127) {
                    data.write(0x80 | text.length >> 8);
                    data.write(text.length);
                } else {
                    data.write(text.length);
                }
            }
            data.write(text, 0, text.length);
            data.write(0);
            if (!utf8) data.write(0);
        }
        while (data.size() % 4 != 0) data.write(0);

        int shift = offsets.length * 4;
        int styleBytes = styles > 0 ? poolSize - stylesStart : 0;
        int size = stringsStart + shift + data.size() + styleBytes;
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.put(xml, pool, header + count * 4);
        for (int offset : offsets) out.putInt(offset);
        out.put(xml, pool + header + count * 4, stringsStart - header - count * 4); // style offsets
        out.put(data.toByteArray());
        out.put(xml, pool + poolSize - styleBytes, styleBytes);
        out.putInt(4, size).putInt(8, count + offsets.length).putInt(16, flags & ~SORTED).putInt(20, stringsStart + shift);
        if (styles > 0) out.putInt(24, stringsStart + shift + data.size());
        return out.array();
    }

    private int u16(int at) {
        return in.getShort(at) & 0xffff;
    }

    private static InstallException broken(String why) {
        return new InstallException("The game's manifest couldn't be changed (" + why + "). Nothing was changed.");
    }
}
