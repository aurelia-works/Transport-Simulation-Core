package org.mtr.core.data;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.simulation.Simulator;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * The previous platform a vehicle reports (PIDS, announcements). At the first stop of a route that doesn't repeat it used to be the last platform of the route,
 * because index -1 wraps to the end in {@link org.mtr.core.tool.Utilities#getElement}.
 */
public final class DepotPlatformRouteInfoTests {

	@Test
	public void firstStopHasNoPreviousPlatform() throws ReflectiveOperationException {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		final Platform[] platforms = new Platform[3];
		for (int i = 0; i < platforms.length; i++) {
			platforms[i] = new Platform(new Position(i * 100, 0, 0), new Position(i * 100 + 10, 0, 0), TransportMode.TRAIN, simulator);
		}
		setPlatformsInRoute(depot, platforms);

		depot.setRepeatInfinitely(false);
		Assertions.assertNull(previousPlatform(depot, 0));
		Assertions.assertSame(platforms[0], previousPlatform(depot, 1));
		Assertions.assertSame(platforms[1], previousPlatform(depot, 2));

		// A route that repeats goes round, so its first stop follows its last
		depot.setRepeatInfinitely(true);
		Assertions.assertSame(platforms[2], previousPlatform(depot, 0));
		Assertions.assertSame(platforms[0], previousPlatform(depot, 1));
	}

	private static void setPlatformsInRoute(Depot depot, Platform[] platforms) throws ReflectiveOperationException {
		final Field field = Depot.class.getDeclaredField("platformsInRoute");
		field.setAccessible(true);
		@SuppressWarnings("unchecked") final ObjectArrayList<Object> platformsInRoute = (ObjectArrayList<Object>) field.get(depot);
		final Class<?> detailsClass = Class.forName(Depot.class.getName() + "$PlatformRouteDetails");
		final Constructor<?> constructor = detailsClass.getDeclaredConstructor(Platform.class, Route.class, int.class);
		constructor.setAccessible(true);
		for (int i = 0; i < platforms.length; i++) {
			platformsInRoute.add(constructor.newInstance(platforms[i], null, i));
		}
	}

	private static Platform previousPlatform(Depot depot, int stopIndex) throws ReflectiveOperationException {
		final Field field = VehicleExtraData.VehiclePlatformRouteInfo.class.getDeclaredField("previousPlatform");
		field.setAccessible(true);
		return (Platform) field.get(depot.getVehiclePlatformRouteInfo(stopIndex));
	}
}
