package ch.sbb.pfi.netzgrafikeditor.converter.core;

import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.GtfsSupplyBuilder;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.GtfsSchedule;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.StopTime;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.matsim.MatsimSupplyBuilder;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RollingStockRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.SupplyBuilder;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoInfrastructureRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoRollingStockRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoVehicleCircuitsPlanner;
import ch.sbb.pfi.netzgrafikeditor.converter.core.validation.ValidationStrategy;
import ch.sbb.pfi.netzgrafikeditor.converter.io.gtfs.GtfsScheduleWriter;
import ch.sbb.pfi.netzgrafikeditor.converter.io.matsim.TransitScheduleXmlWriter;
import ch.sbb.pfi.netzgrafikeditor.converter.io.netzgrafik.JsonFileReader;
import ch.sbb.pfi.netzgrafikeditor.converter.test.TestFile;
import ch.sbb.pfi.netzgrafikeditor.converter.util.time.ServiceDayTime;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.matsim.api.core.v01.Scenario;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Converts a trainrun with a gap: the Netzgrafik-Editor keeps the remaining sections of a trainrun, with the same
 * trainrun id, after a section in its middle was deleted.
 * <p>
 * The network graphics are made from {@code simple.json}, in which one trainrun runs from A over B and C to D every
 * hour: without the section from B to C, it has the parts A to B and C to D; without any transition, each of its three
 * sections is a part.
 */
class DisconnectedTrainrunIT {

    private static final TestFile SIMPLE = new TestFile("ng/cases", "simple.json");
    private static final int MIDDLE_SECTION_ID = 4;
    private static final Set<String> ALL_STOPS = Set.of("A", "B", "C", "D");

    @TempDir
    private Path directory;

    private static Set<String> getServedStops(GtfsSchedule schedule) {
        return schedule.getStopTimes().stream().map(StopTime::getStopId).collect(Collectors.toSet());
    }

    private static NetworkGraphicConverterConfig config(boolean useTrainNamesAsIds) {
        return NetworkGraphicConverterConfig.builder()
                .useTrainNamesAsIds(useTrainNamesAsIds)
                .serviceDayStart(ServiceDayTime.of(6, 0, 0))
                .serviceDayEnd(ServiceDayTime.of(8, 0, 0))
                .build();
    }

    @Test
    void shouldPreserveAllPartsInWrittenGtfs() throws IOException {
        Path input = createNetworkGraphic("one_way", true, false);
        Path output = Files.createDirectory(directory.resolve("gtfs"));
        GtfsSchedule[] result = new GtfsSchedule[1];

        new NetworkGraphicConverter<>(config(true), new JsonFileReader(input), gtfsSupplyBuilder(), schedule -> {
            result[0] = schedule;
            new GtfsScheduleWriter(output, false).save(schedule);
        }).run();

        assertTrue(Files.exists(output.resolve("trips.txt")));
        assertTrue(Files.exists(output.resolve("stop_times.txt")));
        assertEquals(ALL_STOPS, getServedStops(result[0]));
    }

    @Test
    void shouldPreserveAllPartsInWrittenMatsim() throws IOException {
        Path input = createNetworkGraphic("one_way", true, false);
        Path output = Files.createDirectory(directory.resolve("matsim"));
        RollingStockRepository rollingStockRepository = new NoRollingStockRepository();
        SupplyBuilder<Scenario> builder = new MatsimSupplyBuilder(new NoInfrastructureRepository(),
                rollingStockRepository, new NoVehicleCircuitsPlanner(rollingStockRepository),
                ValidationStrategy.WARN_ON_ISSUES);
        Scenario[] result = new Scenario[1];

        new NetworkGraphicConverter<>(config(true), new JsonFileReader(input), builder, scenario -> {
            result[0] = scenario;
            new TransitScheduleXmlWriter(output).save(scenario);
        }).run();

        long routes = result[0].getTransitSchedule()
                .getTransitLines()
                .values()
                .stream()
                .mapToLong(line -> line.getRoutes().size())
                .sum();
        assertTrue(Files.exists(output.resolve("transitSchedule.xml.gz")));
        assertEquals(2, routes);
    }

    @Test
    void shouldKeepTrainrunWithoutGapUnchanged() throws IOException {
        GtfsSchedule schedule = convert(SIMPLE.getPath(), true);

        assertEquals(1, schedule.getRoutes().size());
        assertEquals(ALL_STOPS, getServedStops(schedule));
    }

    @Test
    void shouldPreserveBothDirectionsOfEachPart() throws IOException {
        GtfsSchedule schedule = convert(createNetworkGraphic("round_trip", true, false), true);

        // two parts, each with two departures per direction
        assertEquals(ALL_STOPS, getServedStops(schedule));
        assertEquals(2, schedule.getRoutes().size());
        assertEquals(8, schedule.getTrips().size());
    }

    @Test
    void shouldPreserveThreeParts() throws IOException {
        GtfsSchedule schedule = convert(createNetworkGraphic("one_way", false, false), true);

        // three parts, each with two departures
        assertEquals(3, schedule.getRoutes().size());
        assertEquals(6, schedule.getTrips().size());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void shouldNotDependOnTheOrderOfTheSections(boolean useTrainNamesAsIds) throws IOException {
        GtfsSchedule original = convert(createNetworkGraphic("one_way", true, false), useTrainNamesAsIds);
        GtfsSchedule reversed = convert(createNetworkGraphic("one_way", true, true), useTrainNamesAsIds);

        assertEquals(ALL_STOPS, getServedStops(original));
        assertEquals(ALL_STOPS, getServedStops(reversed));
        assertEquals(original.getTrips().size(), reversed.getTrips().size());
    }

    private GtfsSchedule convert(Path input, boolean useTrainNamesAsIds) throws IOException {
        GtfsSchedule[] result = new GtfsSchedule[1];
        new NetworkGraphicConverter<>(config(useTrainNamesAsIds), new JsonFileReader(input), gtfsSupplyBuilder(),
                schedule -> result[0] = schedule).run();

        return result[0];
    }

    private SupplyBuilder<GtfsSchedule> gtfsSupplyBuilder() {
        RollingStockRepository rollingStockRepository = new NoRollingStockRepository();

        return new GtfsSupplyBuilder(new NoInfrastructureRepository(), rollingStockRepository,
                new NoVehicleCircuitsPlanner(rollingStockRepository));
    }

    /**
     * Create a network graphic from the simple test case, with all transitions removed: without the middle section,
     * as the Netzgrafik-Editor leaves the trainrun after deleting it, or with all three sections as parts of their own.
     */
    private Path createNetworkGraphic(String direction, boolean deleteMiddleSection, boolean reverseSections) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode networkGraphic = (ObjectNode) mapper.readTree(SIMPLE.getPath().toFile());

        List<JsonNode> sections = new ArrayList<>();
        for (JsonNode section : networkGraphic.get("trainrunSections")) {
            if (!deleteMiddleSection || section.get("id").asInt() != MIDDLE_SECTION_ID) {
                sections.add(section);
            }
        }
        networkGraphic.putArray("trainrunSections").addAll(reverseSections ? sections.reversed() : sections);

        for (JsonNode node : networkGraphic.get("nodes")) {
            ((ArrayNode) node.get("transitions")).removeAll();

            if (deleteMiddleSection) {
                ArrayNode ports = (ArrayNode) node.get("ports");
                for (int i = ports.size() - 1; i >= 0; i--) {
                    if (ports.get(i).get("trainrunSectionId").asInt() == MIDDLE_SECTION_ID) {
                        ports.remove(i);
                    }
                }
            }
        }

        ((ObjectNode) networkGraphic.get("trainruns").get(0)).put("direction", direction);

        Path file = Files.createTempFile(directory, "network-graphic-", ".json");
        mapper.writeValue(file.toFile(), networkGraphic);

        return file;
    }

}
