package me.zhanghai.android.files.provider.common;

import com.hierynomus.smbj.connection.AuthenticatedTransportFactory;
import com.hierynomus.smbj.connection.Connection;
import me.zhanghai.android.files.provider.smb.client.SmbDownload;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import java.util.ArrayDeque;
import org.mockito.MockedStatic;
import kotlin.Unit;

import com.hierynomus.msfscc.fileinformation.FileAllInformation;
import com.hierynomus.mssmb2.messages.SMB2ReadResponse;
import com.hierynomus.smbj.common.SMBRuntimeException;
import com.hierynomus.smbj.share.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java8.nio.file.CopyOption;
import java8.nio.file.FileAlreadyExistsException;
import java8.nio.file.FileSystem;
import java8.nio.file.NoSuchFileException;
import java8.nio.file.StandardCopyOption;
import java8.nio.file.attribute.BasicFileAttributeView;
import java8.nio.file.attribute.BasicFileAttributes;
import java8.nio.file.attribute.FileTime;
import java8.nio.file.spi.FileSystemProvider;
import me.zhanghai.android.files.provider.linux.LinuxFileSystem;
import me.zhanghai.android.files.provider.linux.LinuxPath;
import me.zhanghai.android.files.provider.smb.SmbPath;
import me.zhanghai.android.files.provider.smb.client.FileByteChannel;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;
import org.mockito.invocation.InvocationOnMock;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

/** Exercise ordinary Path.copyTo/moveTo, the actual download window and the output/close scopes.
 * Providers bridge to host temp files. The SMB file delivers local buffers through controlled futures. */
public class SmbDownloadRetentionTest {
    private static final int BLOCK = 1024 * 1024;
    private static final byte[] OTHER = {11, 19, 37};
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    @Rule public TestName testName = new TestName();
    private java.nio.file.Path sourceFile, targetFile, neighbor;
    private final byte[] data = new byte[2 * BLOCK + 19];
    private final SmbPath source = mock(SmbPath.class);
    private final LinuxPath target = mock(LinuxPath.class);
    private final BasicFileAttributeView times = mock(BasicFileAttributeView.class);
    private final IOException readError = new IOException("read"), writeError = new IOException("write");
    private final IOException outputError = new IOException("output close"), sourceError = new IOException("source close");
    private final IOException cleanupError = new IOException("cleanup");
    private boolean lostDeleteReply, failSourceOpen;
    private boolean failRead, failWrite, failOutputClose, failSourceClose, failCleanup;
    private boolean cancel, raceAtCreate, replaceDuringWrite, outputClosed, sourceClosed;
    private int wireReads, genericOpens, deletes;
    private Object targetKey = new Object();
    private File smb;

    @Before public void setUp() throws Exception {
        sourceFile = folder.getRoot().toPath().resolve("source");
        targetFile = sourceFile.resolveSibling("target");
        neighbor = sourceFile.resolveSibling("neighbor");
        new Random(14001).nextBytes(data);
        Files.write(sourceFile,data);
        Files.write(neighbor,OTHER);
        FileSystem remote = mock(FileSystem.class);
        LinuxFileSystem local = mock(LinuxFileSystem.class);
        FileSystemProvider input = mock(FileSystemProvider.class,this::sourceCall);
        FileSystemProvider output = mock(FileSystemProvider.class,this::targetCall);
        when(source.getFileSystem()).thenReturn(remote);
        when(target.getFileSystem()).thenReturn(local);
        when(remote.provider()).thenReturn(input);
        when(local.provider()).thenReturn(output);
        smb = mock(File.class,this::smbCall);
        FileAllInformation info = mock(FileAllInformation.class,RETURNS_DEEP_STUBS);
        when(info.getStandardInformation().getEndOfFile()).thenReturn((long)data.length);
        doReturn(info).when(smb).getFileInformation(FileAllInformation.class);
    }
    @After public void checkNeighbor() throws Exception {
        Thread.interrupted();
        if (neighbor != null) assertArrayEquals(OTHER,Files.readAllBytes(neighbor));
    }

    private Object sourceCall(InvocationOnMock call) throws Throwable {
        switch (call.getMethod().getName()) {
            case "readAttributes": return attributes(sourceFile);
            case "newByteChannel":
                if (failSourceOpen) throw sourceError;
                return new FileByteChannel(smb,false);
            case "newInputStream":
                if (failSourceOpen) throw sourceError;
                genericOpens++;
                return new FilterInputStream(Files.newInputStream(sourceFile)) {
                    @Override public void close() throws IOException {
                        super.close();
                        sourceClosed = true;
                        if (failSourceClose) throw sourceError;
                    }
                };
            case "delete":
                Files.delete(sourceFile);
                if (lostDeleteReply) throw sourceError;
                return null;
            default: return RETURNS_DEFAULTS.answer(call);
        }
    }
    private Object smbCall(InvocationOnMock call) throws Throwable {
        switch (call.getMethod().getName()) {
            case "readAsync":
                int offset = Math.toIntExact(call.<Long>getArgument(0));
                int length = call.getArgument(1);
                wireReads++;
                CompletableFuture<SMB2ReadResponse> future = new CompletableFuture<>();
                if (failRead && offset >= BLOCK) future.completeExceptionally(readError);
                else {
                    SMB2ReadResponse response = mock(SMB2ReadResponse.class,RETURNS_DEEP_STUBS);
                    when(response.getData()).thenReturn(Arrays.copyOfRange(data,offset,offset+length));
                    future.complete(response);
                }
                return future;
            case "close":
                sourceClosed = true;
                if (failSourceClose) throw new SMBRuntimeException(sourceError);
                return null;
            default: return RETURNS_DEEP_STUBS.answer(call);
        }
    }
    private BasicFileAttributes attributes(java.nio.file.Path file) throws IOException {
        if (!Files.exists(file)) throw new NoSuchFileException(file.toString());
        BasicFileAttributes stat = mock(BasicFileAttributes.class);
        when(stat.isRegularFile()).thenReturn(true);
        when(stat.size()).thenReturn(Files.size(file));
        when(stat.fileKey()).thenReturn(targetKey);
        FileTime time = FileTime.fromMillis(123456);
        when(stat.lastModifiedTime()).thenReturn(time);
        when(stat.lastAccessTime()).thenReturn(time);
        when(stat.creationTime()).thenReturn(time);
        return stat;
    }
    private Object targetCall(InvocationOnMock call) throws Throwable {
        switch (call.getMethod().getName()) {
            case "readAttributes": return attributes(targetFile);
            case "checkAccess":
                if (!Files.exists(targetFile)) throw new NoSuchFileException("target");
                return null;
            case "newOutputStream":
                java8.nio.file.OpenOption[] options = (java8.nio.file.OpenOption[])call.getRawArguments()[1];
                assertTrue(Arrays.asList(options).contains(java8.nio.file.StandardOpenOption.CREATE_NEW));
                if (raceAtCreate) Files.write(targetFile,OTHER,StandardOpenOption.CREATE_NEW);
                try {
                    return sink(Files.newOutputStream(targetFile,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE));
                } catch (java.nio.file.FileAlreadyExistsException e) {
                    throw new FileAlreadyExistsException(targetFile.toString());
                }
            case "deleteIfExists": case "delete":
                deletes++;
                if (failCleanup) throw cleanupError;
                return Files.deleteIfExists(targetFile);
            case "getFileAttributeView": return times;
            default: return RETURNS_DEFAULTS.answer(call);
        }
    }
    private OutputStream sink(OutputStream real) {
        return new OutputStream() {
            int written;
            @Override public void write(int b) throws IOException { write(new byte[]{(byte)b},0,1); }
            @Override public void write(byte[] b,int offset,int length) throws IOException {
                if (written != 0 && failWrite) throw writeError;
                real.write(b,offset,length);
                written += length;
                if (replaceDuringWrite) {
                    real.close();
                    Files.move(targetFile,targetFile.resolveSibling("detached"));
                    Files.write(targetFile,OTHER,StandardOpenOption.CREATE_NEW);
                    targetKey = new Object();
                    throw writeError;
                }
                if (cancel) Thread.currentThread().interrupt();
            }
            @Override public void close() throws IOException {
                real.close();
                if (failOutputClose) throw outputError;
                outputClosed = true;
            }
        };
    }
    private void copy(CopyOption... options) throws IOException { PathExtensionsKt.copyTo(source,target,options); }
    private void assertComplete() throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] targetHash = digest.digest(Files.readAllBytes(targetFile));
        assertArrayEquals(digest.digest(Files.readAllBytes(sourceFile)),targetHash);
        assertTrue(outputClosed);
        StringBuilder hex = new StringBuilder();
        for (byte b : targetHash) hex.append(String.format("%02x",b));
        System.out.println("retained " + testName.getMethodName() + " " + Files.size(targetFile) + " " + hex);
    }
    private static boolean causedBy(Throwable failure,Throwable wanted) {
        for (; failure != null; failure = failure.getCause()) if (failure == wanted) return true;
        return false;
    }

    private void checkAbandonedRead(boolean complete, boolean error) throws Exception {
        AtomicLong now = new AtomicLong();
        ArrayDeque<Runnable> ticks = new ArrayDeque<>();
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        doAnswer(invocation -> { ticks.add(invocation.getArgument(0)); return null; }).when(scheduler)
                .schedule(any(Runnable.class), anyLong(), any(TimeUnit.class));
        CompletableFuture<SMB2ReadResponse> last = new CompletableFuture<>();
        File controlled = mock(File.class, invocation -> {
            if (invocation.getMethod().getName().equals("readAsync") && invocation.<Long>getArgument(0) > 0)
                return last;
            return smbCall(invocation);
        });
        FileAllInformation info = mock(FileAllInformation.class, RETURNS_DEEP_STUBS);
        when(info.getStandardInformation().getEndOfFile()).thenReturn(2L);
        doReturn(info).when(controlled).getFileInformation(FileAllInformation.class);
        Connection owner = controlled.getDiskShare().getTreeConnect().getSession().getConnection();
        when(owner.isConnected()).thenReturn(true);
        when(controlled.getDiskShare().getTreeConnect().getConfig().getReadTimeout()).thenReturn(10L);
        OutputStream broken = new OutputStream() {
            @Override public void write(int b) throws IOException { throw writeError; }
        };
        java.lang.reflect.Field field = SmbDownload.class.getDeclaredField("memory");
        field.setAccessible(true);
        Semaphore memory = (Semaphore)field.get(null);
        int initial = memory.availablePermits();
        try (MockedStatic<AuthenticatedTransportFactory> transport =
                     mockStatic(AuthenticatedTransportFactory.class)) {
            transport.when(() -> AuthenticatedTransportFactory.retire(eq(owner), any()))
                    .thenAnswer(invocation -> { when(owner.isConnected()).thenReturn(false); return null; });
            assertSame(writeError, assertThrows(IOException.class, () ->
                    SmbDownload.Companion.withWindow(2, now::get, scheduler, window -> {
                        window.copy(controlled, broken, 2, 1, 0, null);
                        return Unit.INSTANCE;
                    })));
            assertEquals(initial - 11, memory.availablePermits());
            now.set(9_000_000L);
            ticks.remove().run();
            transport.verifyNoInteractions();
            if (complete && error) last.completeExceptionally(readError);
            else if (complete) last.complete(mock(SMB2ReadResponse.class));
            now.set(10_000_000L);
            ticks.remove().run();
            if (complete) transport.verifyNoInteractions();
            else transport.verify(() -> AuthenticatedTransportFactory.retire(eq(owner), any()));
            assertTrue(ticks.isEmpty());
            assertEquals(initial, memory.availablePermits());
        }
    }

    @Test public void lateReadSuccessReturnsAdmissionWithoutRetirement() throws Exception { checkAbandonedRead(true, false); }
    @Test public void terminalReadFailureReturnsAdmissionWithoutRetirement() throws Exception { checkAbandonedRead(true, true); }
    @Test public void missingReadAtDeadlineReclaimsAdmission() throws Exception { checkAbandonedRead(false, false); }

    @Test public void largeDownloadAndAttributes() throws Exception {
        copy(StandardCopyOption.COPY_ATTRIBUTES);
        assertComplete();
        assertEquals(3,wireReads);
        assertEquals(0,genericOpens);
        assertTrue(sourceClosed);
        verify(times).setTimes(any(),any(),any());
    }
    @Test public void midReadFailureRetainsPartialTarget() {
        failRead = true;
        assertTrue(causedBy(assertThrows(IOException.class,() -> copy()),readError));
        assertTrue(Files.exists(targetFile));
        assertEquals(0, deletes);
    }
    @Test public void midWriteFailureRetainsPartialTarget() {
        failWrite = true;
        assertSame(writeError,assertThrows(IOException.class,() -> copy()));
        assertTrue(Files.exists(targetFile));
        assertEquals(0, deletes);
    }
    @Test public void localCloseFailureRetainsTarget() {
        failOutputClose = true;
        assertSame(outputError,assertThrows(IOException.class,() -> copy()));
        assertFalse(outputClosed);
        assertTrue(Files.exists(targetFile));
        assertEquals(0, deletes);
    }
    @Test public void remoteCloseFailurePreservesCompleteLocalTarget() throws Exception {
        failSourceClose = true;
        assertTrue(causedBy(assertThrows(IOException.class,() -> copy()),sourceError));
        assertComplete();
        assertEquals(0,deletes);
        verifyNoInteractions(times);
    }
    @Test public void cancellationRetainsPartialTarget() {
        cancel = true;
        assertThrows(InterruptedIOException.class,() -> copy());
        assertTrue(Files.exists(targetFile));
        assertEquals(0, deletes);
        assertTrue(sourceClosed);
    }
    @Test public void writeAndBothCloseFailuresPreservePrimaryError() {
        failWrite = failOutputClose = failSourceClose = true;
        Throwable primary = assertThrows(IOException.class,() -> copy());
        assertSame(writeError,primary);
        assertEquals(2,primary.getSuppressed().length);
        assertSame(outputError,primary.getSuppressed()[0]);
        assertTrue(causedBy(primary.getSuppressed()[1],sourceError));
        assertTrue(Files.exists(targetFile));
        assertEquals(0, deletes);
    }
    @Test public void unsafeCleanupIsNotAttemptedAfterWriteFailure() throws Exception {
        failWrite = failCleanup = true;
        assertSame(writeError,assertThrows(IOException.class,() -> copy()));
        assertEquals(0, writeError.getSuppressed().length);
        assertEquals(0, deletes);
        assertEquals(BLOCK,Files.size(targetFile));
    }
    @Test public void missingFileKeyAllowsSuccessfulDownload() throws Exception {
        targetKey = null;
        copy();
        assertComplete();
    }
    @Test public void unidentifiablePartialIsNotUnlinkedByName() throws Exception {
        targetKey = null;
        failWrite = true;
        assertSame(writeError,assertThrows(IOException.class,() -> copy()));
        assertEquals(BLOCK,Files.size(targetFile));
        assertEquals(0,deletes);
    }
    @Test public void conflictKeepsExistingFile() throws Exception {
        Files.write(targetFile,OTHER);
        assertThrows(FileAlreadyExistsException.class,() -> copy());
        assertArrayEquals(OTHER,Files.readAllBytes(targetFile));
        assertEquals(0,deletes);
    }
    @Test public void losingExclusiveCreateKeepsOtherFile() throws Exception {
        raceAtCreate = true;
        assertThrows(FileAlreadyExistsException.class,() -> copy());
        assertArrayEquals(OTHER,Files.readAllBytes(targetFile));
        assertEquals(0,deletes);
    }
    @Test public void replacementDuringCopyIsNotCleanedUp() throws Exception {
        replaceDuringWrite = true;
        assertSame(writeError,assertThrows(IOException.class,() -> copy()));
        assertArrayEquals(OTHER,Files.readAllBytes(targetFile));
        assertEquals(0,deletes);
    }
    @Test public void unreadableSourcePreservesExistingOverwriteTargetAtBothSizes() throws Exception {
        Files.write(targetFile, OTHER);
        failSourceOpen = true;
        for (int bytes : new int[] {data.length, 5}) {
            Files.write(sourceFile, Arrays.copyOf(data, bytes));
            assertSame(sourceError, assertThrows(IOException.class, () -> copy(StandardCopyOption.REPLACE_EXISTING)));
            assertArrayEquals(OTHER, Files.readAllBytes(targetFile));
        }
        assertEquals(0, deletes);
    }

    @Test public void authorizedOverwriteCompletes() throws Exception {
        Files.write(targetFile,OTHER);
        copy(StandardCopyOption.REPLACE_EXISTING);
        assertComplete();
    }
    @Test public void authorizedOverwriteFailureRetainsNewPartial() throws Exception {
        Files.write(targetFile,OTHER);
        failWrite = true;
        assertSame(writeError,assertThrows(IOException.class,() -> copy(StandardCopyOption.REPLACE_EXISTING)));
        assertTrue(Files.exists(targetFile));
        assertEquals(1, deletes);
    }
    @Test public void ordinaryCopyAtThresholdPreservesExistingBehavior() throws Exception {
        Files.write(sourceFile,Arrays.copyOf(data,BLOCK));
        failSourceClose = true;
        assertSame(sourceError,assertThrows(IOException.class,() -> copy()));
        assertEquals(1,genericOpens);
        assertEquals(0,wireReads);
        assertComplete();
    }
    @Test public void committedSourceDeleteWithLostReplyPreservesTheOnlyCopy() throws Exception {
        lostDeleteReply = true;
        assertSame(sourceError, assertThrows(IOException.class, () -> PathExtensionsKt.moveTo(source, target)));
        assertFalse(Files.exists(sourceFile));
        assertArrayEquals(data, Files.readAllBytes(targetFile));
        assertEquals(0, deletes);
    }

    @Test public void smallDownloadDoesNotUnlinkAReplacement() throws Exception {
        Files.write(sourceFile, Arrays.copyOf(data, BLOCK));
        replaceDuringWrite = true;
        assertSame(writeError, assertThrows(IOException.class, this::copy));
        assertArrayEquals(OTHER, Files.readAllBytes(targetFile));
        assertEquals(0, deletes);
    }

    @Test public void failedCrossProviderMoveKeepsSource() throws Exception {
        failSourceClose = true;
        assertSame(sourceError,assertThrows(IOException.class,() -> PathExtensionsKt.moveTo(source,target)));
        assertEquals(1,genericOpens);
        assertEquals(0,wireReads);
        assertComplete();
    }
}
