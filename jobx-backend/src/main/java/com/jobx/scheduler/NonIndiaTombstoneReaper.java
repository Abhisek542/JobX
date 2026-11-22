package com.jobx.scheduler;

import com.jobx.repository.ExpiredJobRepository;
import com.jobx.scorer.IndiaLocationFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gives postings rejected as non-Indian a second look after the classifier
 * improves.
 *
 * FetchScheduler tombstones each NON_INDIA posting with the
 * {@link IndiaLocationFilter#CLASSIFIER_VERSION} that rejected it, so the
 * posting isn't paid for again every cycle. When someone fixes a rule or adds
 * a missing Indian town and bumps the version, this deletes the older
 * tombstones once at startup; the next cycle sees those postings as new and
 * the current rules decide. A mistakenly rejected Indian job is therefore
 * stuck only until the next version bump, with no manual SQL step (deploys
 * are manual, and a separate step would be forgotten).
 *
 * Cost: one round of detail calls for those postings on the detail-call
 * fetchers, which is fine for an occasional bump.
 */
@Component
@Slf4j
public class NonIndiaTombstoneReaper {

    private final ExpiredJobRepository expiredJobRepository;

    public NonIndiaTombstoneReaper(ExpiredJobRepository expiredJobRepository) {
        this.expiredJobRepository = expiredJobRepository;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void reapOutdated() {
        int deleted = expiredJobRepository.deleteOutdatedNonIndia(IndiaLocationFilter.CLASSIFIER_VERSION);
        if (deleted > 0) {
            log.info("Cleared {} non-India tombstones from before classifier v{}; "
                    + "those postings are judged again next cycle", deleted, IndiaLocationFilter.CLASSIFIER_VERSION);
        }
    }
}
