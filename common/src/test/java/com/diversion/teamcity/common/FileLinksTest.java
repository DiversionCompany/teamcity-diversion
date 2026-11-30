package com.diversion.teamcity.common;

import org.junit.Test;

import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileLinksTest {

    @Test
    public void aJunctionIsALinkButAnOtherFileIsNot() {
        assertTrue(FileLinks.isLink(attributes(true, false, true)));
        assertTrue(FileLinks.isLink(attributes(false, true, false)));
        // A deduplicated file on Windows is "other" but not a folder: it is read normally.
        assertFalse(FileLinks.isLink(attributes(false, false, true)));
        assertFalse(FileLinks.isLink(attributes(true, false, false)));
    }

    static BasicFileAttributes attributes(boolean directory, boolean symbolicLink, boolean other) {
        return new BasicFileAttributes() {
            public FileTime lastModifiedTime() { return FileTime.fromMillis(0); }
            public FileTime lastAccessTime() { return FileTime.fromMillis(0); }
            public FileTime creationTime() { return FileTime.fromMillis(0); }
            public boolean isRegularFile() { return !directory && !symbolicLink && !other; }
            public boolean isDirectory() { return directory; }
            public boolean isSymbolicLink() { return symbolicLink; }
            public boolean isOther() { return other; }
            public long size() { return 0; }
            public Object fileKey() { return null; }
        };
    }
}
