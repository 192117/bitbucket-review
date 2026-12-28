package dev.bbreview;

import com.intellij.openapi.progress.ProcessCanceledException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Keep the standalone checks runnable both by JUnit and the sandbox plugin class loader. */
final class ContractSuite {
    private static final String[] NONE = {};
    @Test void mapping() throws Exception { MappingTest.main(NONE); }
    @Test void sharedContract() throws Exception { ContractTest.main(NONE); }
    @Test void attachments() throws Exception { AttachmentTest.main(NONE); }
    @Test void diffAnchors() throws Exception { DiffAnchorsTest.main(NONE); }
    @Test void diffCache() throws Exception { DiffCacheTest.main(NONE); }
    @Test void gitBlobs() throws Exception { GitBlobTest.main(NONE); }
    @Test void markdown() throws Exception { MarkdownTest.main(NONE); }
    @Test void reviewData() throws Exception { ReviewDataTest.main(NONE); }
    @Test void snippets() throws Exception { ReviewSnippetTest.main(NONE); }

    @Test void platformApiPreservesCancellation() {
        var cancellation = new ProcessCanceledException();
        Runnable task = () -> { throw cancellation; };
        var run = PlatformApi.require(Runnable.class, "run");
        assertSame(cancellation, assertThrows(ProcessCanceledException.class, () -> PlatformApi.call(run, task)));
    }

    @Test @DisabledIfSystemProperty(named = "review.skipHttps", matches = "true")
    void localBitbucket() throws Exception { ApiTest.main(NONE); }
}
