package ch.sbb.pfi.netzgrafikeditor.converter.core;

import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.GtfsSupplyBuilder;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Calendar;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.GtfsSchedule;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoInfrastructureRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoRollingStockRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.fallback.NoVehicleCircuitsPlanner;
import ch.sbb.pfi.netzgrafikeditor.converter.io.netzgrafik.JsonFileReader;
import ch.sbb.pfi.netzgrafikeditor.converter.test.TestCase;
import ch.sbb.pfi.netzgrafikeditor.converter.test.TestScenario;
import ch.sbb.pfi.netzgrafikeditor.converter.util.time.ServiceDayTime;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Preserves the operating weekdays of trainruns in GTFS calendars.
 */
class OperatingWeekdaysIT {

    @TempDir
    private Path directory;

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void shouldPreserveOperatingDaysAndOvernightTrips() throws IOException {
        ObjectNode input = read(TestCase.SIMPLE.getPath());
        ((ObjectNode) input.path("metadata").path("trainrunTimeCategories").get(0))
                .putArray("weekday").add(5).add(1).add(2).add(3).add(4).add(1);

        GtfsSchedule schedule = convert(input, "weekday");
        assertEquals(1, schedule.getCalendars().size());
        Calendar calendar = schedule.getCalendars().getFirst();
        assertEquals(Calendar.Type.AVAILABLE, calendar.getMonday());
        assertEquals(Calendar.Type.AVAILABLE, calendar.getTuesday());
        assertEquals(Calendar.Type.AVAILABLE, calendar.getWednesday());
        assertEquals(Calendar.Type.AVAILABLE, calendar.getThursday());
        assertEquals(Calendar.Type.AVAILABLE, calendar.getFriday());
        assertEquals(Calendar.Type.NOT_AVAILABLE, calendar.getSaturday());
        assertEquals(Calendar.Type.NOT_AVAILABLE, calendar.getSunday());
        assertFalse(schedule.getTrips().isEmpty());
        assertTrue(schedule.getTrips().stream().allMatch(trip -> calendar.getServiceId().equals(trip.getServiceId())));
        assertTrue(schedule.getStopTimes().stream().anyMatch(stop -> stop.getStopSequence() == 1
                && stop.getDepartureTime().toSecondOfDay() >= 24 * 3600));
    }

    @Test
    void shouldPreserveTripReferencesAndTransfersWithMixedCalendars() throws IOException {
        ObjectNode input = read(TestScenario.REALISTIC_SCENARIO.getNetworkGraphicFilePath());
        GtfsSchedule baseline = convert(input, "daily");
        ArrayNode categories = ((ObjectNode) input.path("metadata")).withArray("trainrunTimeCategories");
        ObjectNode restricted = ((ObjectNode) categories.get(0)).deepCopy();
        restricted.put("id", 99);
        restricted.putArray("weekday").add(1).add(2).add(3).add(4).add(5);
        categories.add(restricted);
        ObjectNode train = (ObjectNode) input.withArray("trainruns").get(0);
        train.put("trainrunTimeCategoryId", 99);
        String name = train.path("name").asText();

        GtfsSchedule schedule = convert(input, "mixed");
        assertEquals(2, schedule.getCalendars().size());
        Calendar weekdays = schedule.getCalendars().stream()
                .filter(calendar -> calendar.getSaturday() == Calendar.Type.NOT_AVAILABLE)
                .findFirst().orElseThrow();
        assertTrue(schedule.getCalendars()
                .stream()
                .anyMatch(calendar -> Calendar.DEFAULT_ID.equals(calendar.getServiceId())));
        assertEquals(baseline.getRoutes(), schedule.getRoutes());
        assertEquals(baseline.getStopTimes(), schedule.getStopTimes());
        assertEquals(baseline.getTransfers(), schedule.getTransfers());
        assertEquals(baseline.getTrips().size(), schedule.getTrips().size());
        assertTrue(schedule.getTrips().stream().anyMatch(trip -> name.equals(trip.getRouteId())));
        assertTrue(schedule.getTrips().stream().filter(trip -> name.equals(trip.getRouteId()))
                .allMatch(trip -> weekdays.getServiceId().equals(trip.getServiceId())));
        assertTrue(schedule.getTrips().stream().filter(trip -> !name.equals(trip.getRouteId()))
                .allMatch(trip -> Calendar.DEFAULT_ID.equals(trip.getServiceId())));
    }

    @Test
    void shouldPreserveOperatingDaysOfClippedTrips() throws IOException {
        ObjectNode input = read(TestCase.SIMPLE.getPath());
        ((ObjectNode) input.path("metadata").path("trainrunTimeCategories").get(0))
                .putArray("weekday").add(6).add(7);
        NetworkGraphicConverterConfig config = NetworkGraphicConverterConfig.builder().useTrainNamesAsIds(true)
                .serviceDayStart(ServiceDayTime.of(5, 0, 0))
                .serviceDayEnd(ServiceDayTime.of(7, 30, 0))
                .serviceDayBoundary(ServiceDayBoundary.CLIP).build();
        GtfsSchedule schedule = convert(input, "clipped", config);
        Calendar weekend = schedule.getCalendars().getFirst();
        assertEquals(Calendar.Type.NOT_AVAILABLE, weekend.getMonday());
        assertEquals(Calendar.Type.AVAILABLE, weekend.getSaturday());
        assertEquals(Calendar.Type.AVAILABLE, weekend.getSunday());
        assertTrue(schedule.getTrips().stream().anyMatch(trip -> trip.getTripId().contains("_FORWARD_A_B_0_1_")));
        assertTrue(schedule.getTrips().stream().allMatch(trip -> weekend.getServiceId().equals(trip.getServiceId())));
    }

    @Test
    void shouldKeepDailyCalendarForMissingOrEmptyWeekdays() throws IOException {
        ObjectNode input = read(TestCase.SIMPLE.getPath());
        ObjectNode category = (ObjectNode) input.path("metadata").path("trainrunTimeCategories").get(0);
        category.remove("weekday");
        GtfsSchedule missing = convert(input, "missing");
        category.putArray("weekday");
        GtfsSchedule empty = convert(input, "empty");
        assertEquals(List.of(Calendar.builder().build()), missing.getCalendars());
        assertEquals(missing.getCalendars(), empty.getCalendars());
        assertEquals(missing.getTrips(), empty.getTrips());
    }

    private ObjectNode read(Path path) throws IOException {
        return (ObjectNode) mapper.readTree(path.toFile());
    }

    private GtfsSchedule convert(ObjectNode input, String name) throws IOException {
        return convert(input, name, NetworkGraphicConverterConfig.builder().useTrainNamesAsIds(true).build());
    }

    private GtfsSchedule convert(ObjectNode input, String name, NetworkGraphicConverterConfig config) throws IOException {
        Path path = directory.resolve(name + ".json");
        mapper.writeValue(path.toFile(), input);
        NoRollingStockRepository stock = new NoRollingStockRepository();
        GtfsSupplyBuilder builder = new GtfsSupplyBuilder(new NoInfrastructureRepository(), stock,
                new NoVehicleCircuitsPlanner(stock));
        GtfsSchedule[] result = new GtfsSchedule[1];
        new NetworkGraphicConverter<>(config, new JsonFileReader(path), builder,
                schedule -> result[0] = schedule).run();

        assertNotNull(result[0]);
        return result[0];
    }
}
