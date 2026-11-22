package com.jobx.scheduler;

import com.jobx.entity.ExpiredJob;
import com.jobx.repository.ExpiredJobRepository;
import com.jobx.scorer.IndiaLocationFilter;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class NonIndiaTombstoneReaperTest {

    @Test
    void clearsOnlyNonIndiaTombstonesFromOlderClassifierVersions() {
        ExpiredJobRepository repo = mock(ExpiredJobRepository.class);
        when(repo.deleteOutdatedNonIndia(anyInt())).thenCallRealMethod();

        new NonIndiaTombstoneReaper(repo).reapOutdated();

        // TTL tombstones are never touched: the reason is part of the delete.
        verify(repo).deleteByReasonOlderThan(ExpiredJob.Reason.NON_INDIA, IndiaLocationFilter.CLASSIFIER_VERSION);
    }
}
