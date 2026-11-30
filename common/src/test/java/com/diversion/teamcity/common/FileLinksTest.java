package com.diversion.teamcity.common;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class FileLinksTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void aJunctionIsALinkButAnOtherFileIsNot() {
        assertTrue(FileLinks.isLink(attributes(true, false, true)));
        assertTrue(FileLinks.isLink(attributes(false, true, false)));
        // A deduplicated file on Windows is "other" but not a folder: it is read normally.
        assertFalse(FileLinks.isLink(attributes(false, false, true)));
        assertFalse(FileLinks.isLink(attributes(true, false, false)));
    }

    @Test
    public void javaReportsARealWindowsJunctionAsAFolderThatIsAlsoOther() throws Exception {
        TestOs.assumeWindows();
        Path target = temp.newFolder("target").toPath();
        Path junction = temp.getRoot().toPath().resolve("junction");
        TestOs.junction(junction, target);
        Path file = temp.newFile("file.txt").toPath();

        BasicFileAttributes attrs = Files.readAttributes(junction, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        assertTrue(attrs.isDirectory());
        assertTrue(attrs.isOther());
        assertFalse(attrs.isSymbolicLink());
        assertTrue(FileLinks.isLink(junction));
        assertFalse(FileLinks.isLink(target));
        assertFalse(FileLinks.isLink(file));
        assertTrue(FileLinks.isReadableFile(Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)));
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
