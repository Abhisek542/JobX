package com.jobx.fetcher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobx.scorer.CountryHints;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** JsonLd.countryHints: the addressCountry of each jobLocation (India filter PR B). */
class JsonLdCountryHintsTest {

    private static JsonNode json(String s) throws Exception {
        return new ObjectMapper().readTree(s);
    }

    @Test
    void everyPlaceWithACountryIsComplete() throws Exception {
        JsonNode posting = json("""
                {"jobLocation":[
                  {"address":{"addressLocality":"Pune","addressCountry":"IN"}},
                  {"address":{"addressLocality":"Austin","addressCountry":{"@type":"Country","name":"United States"}}}]}""");
        assertEquals(new CountryHints(List.of("IN", "US"), true), JsonLd.countryHints(posting));
    }

    @Test
    void aPlaceWithoutACountryMakesItPartial() throws Exception {
        JsonNode posting = json("""
                {"jobLocation":[
                  {"address":{"addressLocality":"Austin","addressCountry":"US"}},
                  {"address":{"addressLocality":"Pune"}}]}""");
        assertEquals(new CountryHints(List.of("US"), false), JsonLd.countryHints(posting));
    }

    @Test
    void aSingleObjectLocationAndNoLocationAtAll() throws Exception {
        assertEquals(new CountryHints(List.of("IN"), true),
                JsonLd.countryHints(json("{\"jobLocation\":{\"address\":{\"addressCountry\":\"India\"}}}")));
        assertEquals(CountryHints.NONE, JsonLd.countryHints(json("{\"title\":\"x\"}")));
        assertEquals(CountryHints.NONE, JsonLd.countryHints(null));
    }
}
