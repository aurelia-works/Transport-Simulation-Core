package org.mtr.core.data;

import it.unimi.dsi.fastutil.objects.Object2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Utilities;

import java.lang.reflect.Field;
import java.nio.file.Path;

/**
 * Instant deploy runs through a day with trains that pass through each other. At some times of the day two of them ended on top of each other, and
 * both stood there for good: about one new line in eighteen of ATR's line builder.
 */
public final class InstantDeployApartTests implements Utilities {

	@Test
	public void neverTwoTrainsOnTheSameTrack(@TempDir Path directory) {
		final Simulator simulator = new Simulator("test", new String[]{"test"}, directory, false);
		simulator.tick();
		final Siding siding = createLine(simulator);
		final long start = System.currentTimeMillis();
		int most = 0;

		for (int second = 0; second < 300; second += 5) {
			siding.clearVehicles();
			simulator.setCurrentMillis(start + second * MILLIS_PER_SECOND);
			simulator.instantDeployDepots(ObjectArrayList.of(siding.area));
			final ObjectArrayList<Vehicle> vehicles = new ObjectArrayList<>(vehicles(siding));
			vehicles.removeIf(vehicle -> !vehicle.getIsOnRoute());
			Assertions.assertFalse(vehicles.isEmpty(), "no train on its way at second " + second);
			most = Math.max(most, vehicles.size());

			for (int i = 0; i < vehicles.size(); i++) {
				final Object2ObjectAVLTreeMap<Position, Object2ObjectAVLTreeMap<Position, VehiclePosition>> positions = new Object2ObjectAVLTreeMap<>();
				final Object2ObjectAVLTreeMap<Position, Object2ObjectAVLTreeMap<Position, VehiclePosition>> needed = new Object2ObjectAVLTreeMap<>();
				for (int j = 0; j < vehicles.size(); j++) {
					if (j != i) {
						vehicles.get(j).holdTrack(positions, needed);
					}
				}
				Assertions.assertFalse(vehicles.get(i).isOnHeldTrack(positions, needed), "two trains on the same track at second " + second);
			}
		}

		Assertions.assertEquals(2, most, "both trains are out when there is room for them");
	}

	/** Two platforms 600 blocks apart on a single track, and a line that goes to and fro with two trains. */
	private static Siding createLine(Simulator simulator) {
		final Platform platform1 = addPlatform(simulator, 0);
		final Platform platform2 = addPlatform(simulator, 600);
		addRail(simulator, 50, 600);
		addRail(simulator, -100, 0);

		final Position sidingStart = new Position(-150, 0, 0);
		final Position sidingEnd = new Position(-100, 0, 0);
		simulator.rails.add(Rail.newSidingRail(sidingStart, Angle.E, sidingEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Siding siding = new Siding(sidingStart, sidingEnd, 50, TransportMode.TRAIN, simulator);
		siding.setVehicleCars(ObjectArrayList.of(new VehicleCar("test", 20, 2, -5, 5, 0, 0)));
		siding.setMaxVehicles(2);
		simulator.sidings.add(siding);

		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		depot.setCorners(new Position(-160, -5, -5), new Position(-90, 5, 5));
		depot.setRepeatInfinitely(true);
		for (int hour = 0; hour < HOURS_PER_DAY; hour++) {
			depot.setFrequency(hour, 3);
		}
		simulator.depots.add(depot);
		depot.getRouteIds().add(addRoute(simulator, platform1, platform2));
		depot.getRouteIds().add(addRoute(simulator, platform2, platform1));
		simulator.sync();

		Depot.generateDepots(simulator, ObjectArrayList.of(depot));
		for (int i = 0; i < 10000 && depot.getLastGeneratedStatus() == Depot.GeneratedStatus.NONE; i++) {
			simulator.tick();
		}
		Assertions.assertEquals(Depot.GeneratedStatus.SUCCESSFUL, depot.getLastGeneratedStatus());
		simulator.setGameTime(0, 20 * 60 * MILLIS_PER_SECOND, true);
		return siding;
	}

	private static long addRoute(Simulator simulator, Platform from, Platform to) {
		final Route route = new Route(TransportMode.TRAIN, simulator);
		route.getRoutePlatforms().add(new RoutePlatformData(from.getId()));
		route.getRoutePlatforms().add(new RoutePlatformData(to.getId()));
		simulator.routes.add(route);
		return route.getId();
	}

	private static Platform addPlatform(Simulator simulator, long x) {
		final Position start = new Position(x, 0, 0);
		final Position end = new Position(x + 50, 0, 0);
		simulator.rails.add(Rail.newPlatformRail(start, Angle.E, end, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Platform platform = new Platform(start, end, TransportMode.TRAIN, simulator);
		platform.setDwellTime(10 * MILLIS_PER_SECOND);
		simulator.platforms.add(platform);
		return platform;
	}

	private static void addRail(Simulator simulator, long x1, long x2) {
		simulator.rails.add(Rail.newRail(new Position(x1, 0, 0), Angle.E, new Position(x2, 0, 0), Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), 80, 80, false, false, true, false, true, TransportMode.TRAIN));
	}

	@SuppressWarnings("unchecked")
	private static ObjectArraySet<Vehicle> vehicles(Siding siding) {
		try {
			final Field field = Siding.class.getDeclaredField("vehicles");
			field.setAccessible(true);
			return (ObjectArraySet<Vehicle>) field.get(siding);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}
}
