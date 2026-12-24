package org.mtr.core.data;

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
 * The timetable repeats, every in-game day (20 minutes) for most depots. A train more than half of that behind would count as early and
 * wait at the platform with its doors open until the timetable came round again, holding up every train behind it.
 */
public final class LateVehicleDwellTests implements Utilities {

	private static final long DWELL_MILLIS = 10 * MILLIS_PER_SECOND;
	private static final long STEP_MILLIS = 50;

	@Test
	public void lateTrainLeavesThePlatform(@TempDir Path directory) {
		for (int minutesLate = 0; minutesLate <= 20; minutesLate++) {
			final long stopMillis = longestStop(directory.resolve(String.valueOf(minutesLate)), minutesLate * 60 * MILLIS_PER_SECOND).longestStop;
			// Almost a whole timetable late looks the same as a little early for the next departure, so up to two minutes of waiting is fine
			Assertions.assertTrue(stopMillis <= DWELL_MILLIS + 2 * 60 * MILLIS_PER_SECOND, String.format("%s minutes late: stood still for %s seconds", minutesLate, stopMillis / MILLIS_PER_SECOND));
		}
	}

	@Test
	public void earlyTrainStillWaits(@TempDir Path directory) {
		final long stopMillis = longestStop(directory, -60 * MILLIS_PER_SECOND).longestStop;
		Assertions.assertTrue(stopMillis >= 60 * MILLIS_PER_SECOND, String.format("one minute early: stood still for only %s seconds", stopMillis / MILLIS_PER_SECOND));
	}

	@Test
	public void veryEarlyTrainKeepsItsStopsAndTheSpeedLimit(@TempDir Path directory) {
		final Run run = longestStop(directory, -3 * 60 * MILLIS_PER_SECOND);
		Assertions.assertTrue(run.longestStop >= DWELL_MILLIS * 8 / 10 && run.longestStop <= DWELL_MILLIS + 2 * 60 * MILLIS_PER_SECOND, String.format("three minutes early: stood still for %s seconds", run.longestStop / MILLIS_PER_SECOND));
		Assertions.assertTrue(run.topSpeed <= Utilities.kilometersPerHourToMetersPerMillisecond(80) + 0.0001, String.format("three minutes early: ran at %s m/s", run.topSpeed * MILLIS_PER_SECOND));
	}

	private record Run(long longestStop, double topSpeed) {
	}

	/**
	 * Runs one train past three platforms after the clock jumped ahead while it was on its way, as it does after a paused single player game.
	 */
	private static Run longestStop(Path directory, long lateMillis) {
		final Simulator simulator = new Simulator("test", new String[]{"test"}, directory, false);
		simulator.tick();
		final Siding siding = createLine(simulator);
		long now = System.currentTimeMillis();
		simulator.setCurrentMillis(now);

		final Vehicle vehicle = vehicles(siding).iterator().next();
		vehicle.startUp(0, now);
		long stopped = 0;
		long longestStop = 0;
		double topSpeed = 0;
		boolean madeLate = false;

		for (long elapsed = 0; elapsed < 45 * 60 * MILLIS_PER_SECOND && vehicle.getIsOnRoute(); elapsed += STEP_MILLIS) {
			if (!madeLate && elapsed >= 5 * MILLIS_PER_SECOND) {
				now += lateMillis;
				madeLate = true;
			}
			now += STEP_MILLIS;
			simulator.setCurrentMillis(now);
			vehicle.simulate(STEP_MILLIS, null, null);
			stopped = speed(vehicle) == 0 ? stopped + STEP_MILLIS : 0;
			longestStop = Math.max(longestStop, stopped);
			topSpeed = Math.max(topSpeed, speed(vehicle));
		}

		Assertions.assertFalse(vehicle.getIsOnRoute(), "the train should finish its route");
		return new Run(longestStop, topSpeed);
	}

	private static Siding createLine(Simulator simulator) {
		addPlatform(simulator, 0);
		addPlatform(simulator, 600);
		addPlatform(simulator, 1200);
		addRail(simulator, 50, 600);
		addRail(simulator, 650, 1200);
		addRail(simulator, -100, 0);

		final Position sidingStart = new Position(-150, 0, 0);
		final Position sidingEnd = new Position(-100, 0, 0);
		simulator.rails.add(Rail.newSidingRail(sidingStart, Angle.E, sidingEnd, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Siding siding = new Siding(sidingStart, sidingEnd, 50, TransportMode.TRAIN, simulator);
		siding.setVehicleCars(ObjectArrayList.of(new VehicleCar("test", 20, 2, -5, 5, 0, 0)));
		simulator.sidings.add(siding);

		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		depot.setCorners(new Position(-160, -5, -5), new Position(-90, 5, 5));
		simulator.depots.add(depot);

		final Route route = new Route(TransportMode.TRAIN, simulator);
		simulator.platforms.stream().sorted((platform1, platform2) -> Long.compare(platform1.getMidPosition().getX(), platform2.getMidPosition().getX())).forEach(platform -> route.getRoutePlatforms().add(new RoutePlatformData(platform.getId())));
		simulator.routes.add(route);
		depot.getRouteIds().add(route.getId());
		simulator.sync();

		Depot.generateDepots(simulator, ObjectArrayList.of(depot));
		for (int i = 0; i < 10000 && depot.getLastGeneratedStatus() == Depot.GeneratedStatus.NONE; i++) {
			simulator.tick();
		}
		Assertions.assertEquals(Depot.GeneratedStatus.SUCCESSFUL, depot.getLastGeneratedStatus());
		siding.simulateTrain(0, null);
		return siding;
	}

	private static void addPlatform(Simulator simulator, long x) {
		final Position start = new Position(x, 0, 0);
		final Position end = new Position(x + 50, 0, 0);
		simulator.rails.add(Rail.newPlatformRail(start, Angle.E, end, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN));
		final Platform platform = new Platform(start, end, TransportMode.TRAIN, simulator);
		platform.setDwellTime(DWELL_MILLIS);
		simulator.platforms.add(platform);
	}

	private static void addRail(Simulator simulator, long x1, long x2) {
		simulator.rails.add(Rail.newRail(new Position(x1, 0, 0), Angle.E, new Position(x2, 0, 0), Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), 80, 80, false, false, true, false, true, TransportMode.TRAIN));
	}

	@SuppressWarnings("unchecked")
	private static ObjectArraySet<Vehicle> vehicles(Siding siding) {
		return (ObjectArraySet<Vehicle>) read(Siding.class, "vehicles", siding);
	}

	private static double speed(Vehicle vehicle) {
		return (double) read(Vehicle.class.getSuperclass(), "speed", vehicle);
	}

	private static Object read(Class<?> type, String name, Object object) {
		try {
			final Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field.get(object);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}
}
