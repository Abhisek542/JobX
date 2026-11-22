package com.jobx.scorer;

import com.jobx.entity.Job;
import com.jobx.enums.WorkplaceType;
import com.jobx.scorer.IndiaLocationFilter.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The India-only rule. Most rows are location strings copied verbatim from
 * the fetcher fixtures in src/test/resources/fixtures (source in the comment
 * column), the rest are the edge cases decided on 2026-11-22.
 */
class IndiaLocationFilterTest {

    private static Verdict classify(String location) {
        Job job = new Job();
        job.setLocation(location);
        job.applyNormalizedLocation();
        return IndiaLocationFilter.classify(job);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource(delimiter = '|', textBlock = """
            # Real fixture strings: India
            Bengaluru, Karnataka, IND                         | INDIA | amazon
            IN, KA, Bengaluru                                 | INDIA | amazon
            IN, DL, Virtual                                   | INDIA | amazon
            Bangalore                                         | INDIA | ashby
            Mumbai (ex Bombay), Gandhinagar, Pune, Bangalore  | INDIA | capgemini
            Pune, Hyderabad, Chennai (ex Madras), Bangalore   | INDIA | capgemini
            Hyderabad                                         | INDIA | cognizant
            Bangalore, India                                  | INDIA | jobvite
            Remote, India                                     | INDIA | jobvite
            Remote (India)                                    | INDIA | lever
            Bengaluru, Karnataka, India                       | INDIA | smartrecruiters
            Pune, Maharashtra, India                          | INDIA | smartrecruiters
            Chennai, TN, IN                                   | INDIA | successfactors
            Coimbatore, TN, IN                                | INDIA | successfactors
            Gurgaon, HR, IN                                   | INDIA | successfactors
            HYD, TG, IN                                       | INDIA | successfactors
            Noida, UP, IN                                     | INDIA | successfactors
            Remote, KA, IN                                    | INDIA | successfactors
            India - Hyderabad                                 | INDIA | workday
            # Real fixture strings: elsewhere
            Dubai                                             | NON_INDIA | ashby
            Vilnius                                           | NON_INDIA | ashby
            Charlotte, North Carolina, United States          | NON_INDIA | bamboohr
            Katy, Texas                                       | NON_INDIA | bamboohr
            Round Rock                                        | NON_INDIA | gusto
            New York                                          | NON_INDIA | jazzhr
            Atlanta, Georgia                                  | NON_INDIA | jobvite
            Barcelona, Spain                                  | NON_INDIA | jobvite
            Belgrade, Serbia                                  | NON_INDIA | jobvite
            Draper, Utah                                      | NON_INDIA | jobvite
            Durham, North Carolina                            | NON_INDIA | jobvite
            Germany                                           | NON_INDIA | jobvite
            Indianapolis, Indiana                             | NON_INDIA | jobvite
            Jakarta, Indonesia                                | NON_INDIA | jobvite
            Mexico City, Mexico                               | NON_INDIA | jobvite
            Mountain View                                     | NON_INDIA | jobvite
            Poznań, Poland                                    | NON_INDIA | jobvite
            Reading, United Kingdom                           | NON_INDIA | jobvite
            Remote, United States                             | NON_INDIA | jobvite
            Riyadh, Saudi Arabia                              | NON_INDIA | jobvite
            Seoul, Korea (the Republic of)                    | NON_INDIA | jobvite
            Singapore, Singapore                              | NON_INDIA | jobvite
            Tokyo, Japan                                      | NON_INDIA | jobvite
            USA / Remote                                      | NON_INDIA | lever
            Austin, TX                                        | NON_INDIA | rippling
            Bekasi, JB, ID                                    | NON_INDIA | successfactors
            Bucuresti, B, RO                                  | NON_INDIA | successfactors
            Herndon, VA, US                                   | NON_INDIA | successfactors
            Kuala Lumpur, 14, MY                              | NON_INDIA | successfactors
            Ottawa, ON, CA                                    | NON_INDIA | successfactors
            Plano, TX, US                                     | NON_INDIA | successfactors
            Australia - Sydney                                | NON_INDIA | workday
            Brazil - Sao Paulo                                | NON_INDIA | workday
            California - San Francisco                        | NON_INDIA | workday
            Washington - Seattle                              | NON_INDIA | workday
            # Real fixture strings: can't tell, kept
            Location                                          | UNKNOWN | cognizant / successfactors placeholder
            2 Locations                                       | UNKNOWN | workday
            # Q4: any Indian location keeps a multi-location posting
            Bengaluru; London; Singapore                      | INDIA |
            London; Pune                                      | INDIA |
            Bengaluru or Remote (Global)                      | INDIA |
            # Q5: remote and regions
            Remote - India                                    | INDIA |
            Remote (IN)                                       | UNKNOWN | IN alone is never trusted, kept anyway
            India Remote                                      | INDIA |
            Remote - US                                       | NON_INDIA |
            Remote, Europe                                    | NON_INDIA |
            Remote - EMEA                                     | NON_INDIA |
            LATAM                                             | NON_INDIA |
            Remote                                            | UNKNOWN |
            Anywhere                                          | UNKNOWN |
            Worldwide                                         | UNKNOWN |
            Remote (Global)                                   | UNKNOWN |
            APAC                                              | UNKNOWN |
            Asia Pacific                                      | UNKNOWN |
            Asia                                              | UNKNOWN |
            # Ambiguous names
            Indianapolis, IN                                  | NON_INDIA |
            Hosur, TN                                         | INDIA |
            Panaji, GA                                        | INDIA |
            Dehradun, UK                                      | INDIA |
            Kota Kinabalu, Malaysia                           | NON_INDIA |
            Kota, Rajasthan                                   | INDIA |
            Multiple Locations                                | UNKNOWN |
            N/A                                               | UNKNOWN |
            """)
    void classifies(String location, Verdict expected, String source) {
        assertEquals(expected, classify(location));
    }

    @Test
    void aBlankLocationIsUnknownAndKept() {
        assertEquals(Verdict.UNKNOWN, classify(null));
        assertEquals(Verdict.UNKNOWN, classify("   "));
        assertEquals(true, Verdict.UNKNOWN.keep());
        assertEquals(false, Verdict.NON_INDIA.keep());
    }

    @Test
    void anAtsWorkModeHintDoesNotChangeTheCountry() {
        Job job = new Job();
        job.setLocation("London");
        job.setWorkplaceType(WorkplaceType.REMOTE);
        job.applyNormalizedLocation();
        assertEquals(Verdict.NON_INDIA, IndiaLocationFilter.classify(job));
    }
}
