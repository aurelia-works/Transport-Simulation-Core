package org.mtr.core.data;

import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonWriter;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Utilities;

/**
 * After a single player pause the first tick used to simulate the whole pause one second at a time on the server thread,
 * and a pause of over an hour removed every vehicle before replaying the last hour.
 */
public final class SimulatorSkipTimeTests implements Utilities {

	@Test
	public void skippedPauseIsNotCaughtUp() {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final int[] liftTicks = {0};
		simulator.lifts.add(new Lift(simulator) {
			@Override
			public void tick(long millisElapsed) {
				liftTicks[0]++;
			}
		});
		final Siding siding = addDepotWithSiding(simulator);

		simulator.setCurrentMillis(System.currentTimeMillis());
		simulator.tick();
		final String vehicleId = getVehicleId(siding);
		Assertions.assertFalse(vehicleId.isEmpty(), "the siding should have deployed a vehicle");

		// The world was paused for two hours: the wall clock moved on, the simulation didn't
		simulator.setCurrentMillis(System.currentTimeMillis() - 2 * MILLIS_PER_HOUR);
		simulator.skipTime(2 * MILLIS_PER_HOUR);
		liftTicks[0] = 0;
		simulator.tick();

		Assertions.assertTrue(liftTicks[0] <= 2, liftTicks[0] + " catch-up ticks after the pause");
		Assertions.assertEquals(vehicleId, getVehicleId(siding), "the vehicle was removed and redeployed");
		Assertions.assertTrue(System.currentTimeMillis() - simulator.getCurrentMillis() < MILLIS_PER_SECOND);
	}

	@Test
	public void negativeSkipDoesNothing() {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final long millis = System.currentTimeMillis() - MILLIS_PER_HOUR;
		simulator.setCurrentMillis(millis);
		simulator.skipTime(-MILLIS_PER_HOUR);
		Assertions.assertEquals(millis, simulator.getCurrentMillis());
	}

	private static Siding addDepotWithSiding(Simulator simulator) {
		final Position position1 = new Position(0, 0, 0);
		final Position position2 = new Position(64, 0, 0);
		final Rail rail = Rail.newSidingRail(position1, Angle.E, position2, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), TransportMode.TRAIN);
		simulator.rails.add(rail);

		final Siding siding = new Siding(position1, position2, rail.railMath.getLength(), TransportMode.TRAIN, simulator);
		final ObjectArrayList<VehicleCar> vehicleCars = new ObjectArrayList<>();
		vehicleCars.add(new VehicleCar("test", 20, 2, -7, 7, 0, 0));
		siding.setVehicleCars(vehicleCars);
		siding.setMaxVehicles(1);
		simulator.sidings.add(siding);

		final Depot depot = new Depot(TransportMode.TRAIN, simulator);
		depot.setCorners(new Position(-16, -16, -16), new Position(80, 16, 16));
		simulator.depots.add(depot);

		simulator.sync();
		siding.init();
		return siding;
	}

	private static String getVehicleId(Siding siding) {
		final JsonObject jsonObject = new JsonObject();
		siding.serializeFullData(new JsonWriter(jsonObject));
		return jsonObject.getAsJsonArray("vehicles").isEmpty() ? "" : jsonObject.getAsJsonArray("vehicles").get(0).getAsJsonObject().get("id").getAsString();
	}
}
