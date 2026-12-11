package ch.sbb.pfi.netzgrafikeditor.converter.core.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainrunCategoryHaltezeitTest {

    @Test
    void shouldReadNoHaltFromNetworkGraphicJson() throws IOException {
        TrainrunCategoryHaltezeit category = new ObjectMapper().readValue(
                "{\"haltezeit\":2,\"no_halt\":true}", TrainrunCategoryHaltezeit.class);

        assertTrue(category.isNoHalt());
        assertEquals(2.0, category.getHaltezeit());
    }
}
