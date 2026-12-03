package me.zhanghai.android.files.provider.common;

import java.io.IOException;
import java.util.Arrays;
import java8.nio.file.FileSystem;
import java8.nio.file.Path;
import java8.nio.file.StandardCopyOption;
import java8.nio.file.attribute.BasicFileAttributes;
import java8.nio.file.attribute.FileTime;
import java8.nio.file.spi.FileSystemProvider;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class LocalMoveClaimTest {
    private final Path source = mock(Path.class);
    private final Path holding = mock(Path.class);
    private final Path claimed = mock(Path.class);
    private final Path name = mock(Path.class);
    private final BasicFileAttributes original = attributes("source");
    private final BasicFileAttributes replacement = attributes("replacement");
    private boolean replaceBeforeClaim, removedClaim, claimedPresent;

    private static BasicFileAttributes attributes(String key) {
        BasicFileAttributes attrs = mock(BasicFileAttributes.class);
        when(attrs.fileKey()).thenReturn(key);
        when(attrs.lastModifiedTime()).thenReturn(FileTime.fromMillis(1));
        when(attrs.size()).thenReturn(5L);
        return attrs;
    }

    public LocalMoveClaimTest() {
        FileSystem fs = mock(FileSystem.class);
        FileSystemProvider provider = mock(FileSystemProvider.class, call -> {
            switch (call.getMethod().getName()) {
                case "readAttributes": return call.getArgument(0) == source || !replaceBeforeClaim ? original : replacement;
                case "createDirectory": assertSame(holding, call.getArgument(0)); return null;
                case "move":
                    assertSame(source, call.getArgument(0)); assertSame(claimed, call.getArgument(1));
                    assertTrue(Arrays.asList((Object[])call.getRawArguments()[2]).contains(StandardCopyOption.ATOMIC_MOVE));
                    claimedPresent = true;
                    return null;
                case "delete":
                    assertNotSame("original path can now contain someone else's file", source, call.getArgument(0));
                    if (call.getArgument(0) == holding && claimedPresent) throw new IOException("non-empty");
                    if (call.getArgument(0) == claimed) { removedClaim = true; claimedPresent = false; }
                    return null;
                default: return RETURNS_DEFAULTS.answer(call);
            }
        });
        for (Path p : Arrays.asList(source, holding, claimed)) when(p.getFileSystem()).thenReturn(fs);
        when(fs.provider()).thenReturn(provider);
        when(source.getFileName()).thenReturn(name);
        when(source.resolveSibling(anyString())).thenReturn(holding);
        when(holding.resolve(name)).thenReturn(claimed);
    }

    @Test public void movedDirectoryReplacedByRegularFileIsNotDeleted() {
        BasicFileAttributes visited = attributes("source");
        when(visited.isDirectory()).thenReturn(true);
        assertThrows(IOException.class, () -> ForeignCopyMove.INSTANCE.finishLocalFileMove(source, visited));
        assertFalse(removedClaim);
        assertFalse(claimedPresent);
    }
    @Test public void originalPathIsNeverUnlinkedAfterClaim() {
        ForeignCopyMove.INSTANCE.finishLocalFileMove(source, original);
        assertTrue(removedClaim);
    }
    @Test public void substitutionAtLastMomentIsRetainedAtReportedPath() {
        replaceBeforeClaim = true;
        IOException failure = assertThrows(IOException.class, () -> ForeignCopyMove.INSTANCE.finishLocalFileMove(source, original));
        assertTrue(failure.getMessage().contains(claimed.toString()));
        assertFalse(removedClaim);
        assertTrue(claimedPresent);
    }
}
