package com.echovr.installer.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import com.android.apksig.internal.apk.AndroidBinXmlParser;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class BinaryManifestTest {

    /** The elements in order, read by apksig's own parser. */
    private static List<String> elements(byte[] xml) throws Exception {
        List<String> found = new ArrayList<>();
        AndroidBinXmlParser parser = new AndroidBinXmlParser(ByteBuffer.wrap(xml));
        for (int event = parser.getEventType(); event != AndroidBinXmlParser.EVENT_END_DOCUMENT; event = parser.next()) {
            if (event != AndroidBinXmlParser.EVENT_START_ELEMENT) continue;
            StringBuilder s = new StringBuilder(parser.getDepth() + " " + parser.getName());
            for (int i = 0; i < parser.getAttributeCount(); i++) {
                s.append(' ').append(Integer.toHexString(parser.getAttributeNameResourceId(i))).append('=');
                boolean bool = parser.getAttributeValueType(i) == AndroidBinXmlParser.VALUE_TYPE_BOOLEAN;
                s.append(bool ? "" + parser.getAttributeBooleanValue(i) : parser.getAttributeStringValue(i));
            }
            found.add(s.toString());
        }
        return found;
    }

    @Test
    public void addsPermissionsAndFeatures() throws Exception {
        for (boolean utf8 : new boolean[] {false, true}) {
            String longName = String.join("", Collections.nCopies(20, "long_name."));
            byte[] out = BinaryManifest.add(TestFiles.manifest(true, utf8),
                    Arrays.asList("android.permission.INTERNET", "a.NEW", "a.NEW", longName),
                    Arrays.asList(new PatchKit.Feature("a.feature", false), new PatchKit.Feature("a.must", true)));
            assertEquals(Arrays.asList(
                    "1 manifest 0=com.readyatdawn.r15",
                    "2 uses-sdk 101020c=29",
                    "2 uses-permission 1010003=android.permission.INTERNET",
                    "2 uses-permission 1010003=a.NEW",
                    "2 uses-permission 1010003=" + longName,
                    "2 uses-feature 1010003=a.feature 101028e=false",
                    "2 uses-feature 1010003=a.must 101028e=true",
                    "2 application"), elements(out));
            assertArrayEquals("a second time changes nothing", out,
                    BinaryManifest.add(out, Arrays.asList("a.NEW", longName), Collections.singletonList(new PatchKit.Feature("a.must", true))));
        }
    }

    @Test
    public void leavesTheManifestAloneWithoutChanges() throws Exception {
        byte[] xml = TestFiles.manifest(true, false);
        assertSame(xml, BinaryManifest.add(xml, Collections.emptyList(), Collections.emptyList()));
    }

    @Test
    public void refusesDamagedManifests() {
        byte[] xml = TestFiles.manifest(true, false);
        for (int size = 0; size < xml.length; size += 7) {
            byte[] cut = Arrays.copyOf(xml, size);
            assertThrows(InstallException.class, () -> BinaryManifest.add(cut, Collections.singletonList("a.NEW"), Collections.emptyList()));
        }
        assertThrows(InstallException.class, () -> BinaryManifest.add("<manifest/>".getBytes(), Collections.singletonList("a.NEW"), Collections.emptyList()));
    }
}
