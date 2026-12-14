package ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs;

import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Agency;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Calendar;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.GtfsSchedule;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Route;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.RouteType;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Stop;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.StopTime;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Transfer;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.TransferType;
import ch.sbb.pfi.netzgrafikeditor.converter.adapter.gtfs.model.Trip;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.BaseSupplyBuilder;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.ConnectionInfo;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.InfrastructureRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RollingStockRepository;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RouteElement;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RouteElementVisitor;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RoutePass;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.RouteStop;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.StopAccess;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.StopFacilityInfo;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.TransitRouteInfo;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.TransportMode;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.VehicleAllocation;
import ch.sbb.pfi.netzgrafikeditor.converter.core.supply.VehicleCircuitsPlanner;
import ch.sbb.pfi.netzgrafikeditor.converter.util.time.ServiceDayTime;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
public class GtfsSupplyBuilder extends BaseSupplyBuilder<GtfsSchedule> {

    public static final String ROUTE_NAME_FORMAT = "%s: %s - %s";
    private static final List<Integer> EVERY_DAY = List.of(1, 2, 3, 4, 5, 6, 7);

    private final List<Stop> stops = new ArrayList<>();
    private final List<Route> routes = new ArrayList<>();
    private final List<Trip> trips = new ArrayList<>();
    private final List<StopTime> stopTimes = new ArrayList<>();
    private final List<Transfer> transfers = new ArrayList<>();
    private final Map<String, List<Integer>> operatingDaysByLine = new HashMap<>();
    private final Map<List<Integer>, Calendar> calendars = new LinkedHashMap<>();

    private final Set<String> createdRoutes = new HashSet<>();
    private final Map<String, Integer> tripCounts = new HashMap<>();
    private final Map<String, List<RouteElement>> routeElements = new HashMap<>();
    private final Map<Departure, String> tripIds = new HashMap<>();

    public GtfsSupplyBuilder(InfrastructureRepository infrastructureRepository, RollingStockRepository rollingStockRepository, VehicleCircuitsPlanner vehicleCircuitsPlanner) {
        super(infrastructureRepository, rollingStockRepository, vehicleCircuitsPlanner);
    }

    private static String getNameOrIdIfNull(StopFacilityInfo stopFacilityInfo) {
        return stopFacilityInfo.getName().isEmpty() ? stopFacilityInfo.getId() : stopFacilityInfo.getName();
    }

    private static RouteType toGtfsRouteType(TransportMode transportMode) {
        if (transportMode == null) {
            throw new IllegalArgumentException("Input TransportMode cannot be null.");
        }

        return switch (transportMode) {
            case TRAM -> RouteType.TRAM;
            case SUBWAY -> RouteType.SUBWAY;
            case RAIL -> RouteType.RAIL;
            case BUS -> RouteType.BUS;
            case FERRY -> RouteType.FERRY;
            case CABLE_TRAM -> RouteType.CABLE_TRAM;
            case AERIAL_LIFT -> RouteType.AERIAL_LIFT;
            case FUNICULAR -> RouteType.FUNICULAR;
            case TROLLEYBUS -> RouteType.TROLLEYBUS;
            case MONORAIL -> RouteType.MONORAIL;
        };
    }

    @Override
    protected void buildStopFacility(StopFacilityInfo stopFacilityInfo) {
        stops.add(Stop.builder()
                .stopId(stopFacilityInfo.getId())
                .stopName(stopFacilityInfo.getName())
                .stopLat(stopFacilityInfo.getCoordinate().getLatitude())
                .stopLon(stopFacilityInfo.getCoordinate().getLongitude())
                .build());
    }

    @Override
    public void setTransitLineOperatingDays(String lineId, List<Integer> weekdays) {
        if (weekdays == null || weekdays.isEmpty()) {
            return;
        }
        if (weekdays.stream().anyMatch(day -> day == null || day < 1 || day > 7)) {
            log.warn("Unsupported operating weekdays {} for line {}, retaining the daily calendar", weekdays, lineId);
            return;
        }
        operatingDaysByLine.put(lineId, weekdays.stream().distinct().sorted().toList());
    }

    private Calendar calendarFor(String lineId) {
        return calendars.computeIfAbsent(operatingDaysByLine.getOrDefault(lineId, EVERY_DAY),
                GtfsSupplyBuilder::createCalendar);
    }

    private static Calendar createCalendar(List<Integer> weekdays) {
        String serviceId = weekdays.equals(EVERY_DAY) ? Calendar.DEFAULT_ID : "weekday-" + weekdays.stream()
                .map(String::valueOf).collect(Collectors.joining("-"));
        return Calendar.builder()
                .serviceId(serviceId)
                .monday(availability(weekdays, 1))
                .tuesday(availability(weekdays, 2))
                .wednesday(availability(weekdays, 3))
                .thursday(availability(weekdays, 4))
                .friday(availability(weekdays, 5))
                .saturday(availability(weekdays, 6))
                .sunday(availability(weekdays, 7))
                .build();
    }

    private static Calendar.Type availability(List<Integer> weekdays, int day) {
        return weekdays.contains(day) ? Calendar.Type.AVAILABLE : Calendar.Type.NOT_AVAILABLE;
    }

    @Override
    protected void buildDeparture(VehicleAllocation vehicleAllocation) {

        String routeId = vehicleAllocation.getDepartureInfo().getTransitRouteInfo().getId();
        String tripId = String.format("%s_%d", routeId, tripCounts.merge(routeId, 1, Integer::sum));
        tripIds.put(new Departure(routeId, vehicleAllocation.getDepartureInfo().getTime()), tripId);
        List<RouteElement> currentRouteElements = routeElements.get(routeId);

        // create and add trip
        String lineId = vehicleAllocation.getDepartureInfo().getTransitRouteInfo().getTransitLineInfo().getId();
        trips.add(Trip.builder()
                .routeId(lineId)
                .serviceId(calendarFor(lineId).getServiceId())
                .tripId(tripId)
                .tripHeadsign(currentRouteElements.getLast().getStopFacilityInfo().getId())
                .build());

        // create and add stop times: gtfs stop time sequence starts with 1 not 0
        final int[] count = {1};
        final ServiceDayTime[] time = {vehicleAllocation.getDepartureInfo().getTime()};

        for (RouteElement routeElement : currentRouteElements) {
            routeElement.accept(new RouteElementVisitor() {

                @Override
                public void visit(RouteStop routeStop) {
                    Duration travelTime = routeStop.getTravelTime();
                    Duration dwellTime = routeStop.getDwellTime();

                    // set time to arrival time if at start of stop time sequence, which cannot be before midnight
                    if (count[0] == 1) {
                        Duration sinceMidnight = Duration.ofSeconds(time[0].toSecondOfDay());
                        dwellTime = dwellTime.compareTo(sinceMidnight) > 0 ? sinceMidnight : dwellTime;
                        time[0] = time[0].minus(dwellTime);
                    }

                    time[0] = time[0].plus(travelTime);
                    ServiceDayTime arrivalTime = time[0];
                    time[0] = time[0].plus(dwellTime);
                    ServiceDayTime departureTime = time[0];

                    StopAccess access = routeStop.getAccess();
                    stopTimes.add(StopTime.builder()
                            .tripId(tripId)
                            .arrivalTime(arrivalTime)
                            .departureTime(departureTime)
                            .stopId(routeStop.getStopFacilityInfo().getId())
                            .stopSequence(count[0]++)
                            .pickupType(access.isBoarding() ? null : StopTime.NOT_AVAILABLE)
                            .dropOffType(access.isAlighting() ? null : StopTime.NOT_AVAILABLE)
                            .build());
                }

                @Override
                public void visit(RoutePass routePass) {
                    // nothing to do
                }
            });

        }

    }

    /**
     * Builds the minimum transfer time of a stop as a transfer from the stop to itself that requires the time.
     */
    @Override
    protected void buildMinimumTransferTime(StopFacilityInfo stopFacilityInfo, Duration time) {
        transfers.add(Transfer.builder()
                .fromStopId(stopFacilityInfo.getId())
                .toStopId(stopFacilityInfo.getId())
                .transferType(TransferType.MINIMUM_TIME)
                .minTransferTime((int) time.toSeconds())
                .build());
    }

    /**
     * Builds a connection as a timed transfer from the arriving to the departing trip, which takes precedence over a
     * transfer between the stops alone.
     */
    @Override
    protected void buildConnection(ConnectionInfo connectionInfo) {
        String fromTripId = getTripId(connectionInfo.getFromTransitRouteInfo(), connectionInfo.getFromDeparture());
        String toTripId = getTripId(connectionInfo.getToTransitRouteInfo(), connectionInfo.getToDeparture());
        if (fromTripId == null || toTripId == null) {
            log.warn("No trip for connection at {} from {} at {} to {} at {}, skipping",
                    connectionInfo.getStopFacilityInfo().getId(), connectionInfo.getFromTransitRouteInfo().getId(),
                    connectionInfo.getFromDeparture(), connectionInfo.getToTransitRouteInfo().getId(),
                    connectionInfo.getToDeparture());
            return;
        }

        String stopId = connectionInfo.getStopFacilityInfo().getId();
        transfers.add(Transfer.builder()
                .fromStopId(stopId)
                .toStopId(stopId)
                .fromTripId(fromTripId)
                .toTripId(toTripId)
                .transferType(TransferType.TIMED)
                .build());
    }

    @Override
    protected void buildTransferRestriction(StopFacilityInfo stopFacilityInfo) {
        transfers.add(Transfer.builder()
                .fromStopId(stopFacilityInfo.getId())
                .toStopId(stopFacilityInfo.getId())
                .transferType(TransferType.NOT_POSSIBLE)
                .build());
    }

    @Override
    protected GtfsSchedule getResult() {
        return GtfsSchedule.builder()
                .stops(stops)
                .routes(routes)
                .trips(trips)
                .stopTimes(stopTimes)
                .calendars(new ArrayList<>(calendars.values()))
                .transfers(transfers)
                .build();
    }

    private String getTripId(TransitRouteInfo transitRouteInfo, ServiceDayTime departure) {
        return tripIds.get(new Departure(transitRouteInfo.getId(), departure));
    }

    @Override
    protected void buildTransitRoute(TransitRouteContainer transitRouteContainer) {

        // store route elements for stop time creation
        routeElements.put(transitRouteContainer.transitRouteInfo().getId(), transitRouteContainer.routeElements());

        // build transit route names
        String categoryName = transitRouteContainer.transitRouteInfo().getTransitLineInfo().getCategory();
        StopFacilityInfo orig = transitRouteContainer.routeElements().getFirst().getStopFacilityInfo();
        StopFacilityInfo dest = transitRouteContainer.routeElements().getLast().getStopFacilityInfo();
        String routeShortName = String.format(ROUTE_NAME_FORMAT, categoryName, orig.getId(), dest.getId());
        String routeLongName = String.format(ROUTE_NAME_FORMAT, categoryName, getNameOrIdIfNull(orig),
                getNameOrIdIfNull(dest));

        // create and add GTFS route (transit line in the context of the supply builder) if not yet added
        String routeId = transitRouteContainer.transitRouteInfo().getTransitLineInfo().getId();
        if (!createdRoutes.contains(routeId)) {
            routes.add(Route.builder()
                    .routeId(routeId)
                    .agencyId(Agency.DEFAULT_ID)
                    .routeLongName(routeLongName)
                    .routeShortName(routeShortName)
                    .routeType(toGtfsRouteType(
                            transitRouteContainer.transitRouteInfo().getTransitLineInfo().getTransportMode()))
                    .build());
            createdRoutes.add(routeId);
        }
    }

    /**
     * A departure of a transit route, by its time at the first stop of the route.
     */
    private record Departure(String routeId, ServiceDayTime time) {
    }

}
