package org.mtr.core.data;

import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;

import java.lang.reflect.Field;

/**
 * When the wall clock was set back (a manual clock change, an NTP correction or a restored virtual machine), or a save came from a machine
 * whose clock ran ahead, the simulation used to tick with a negative elapsed time, moving vehicles and lifts backwards.
 */
public final class SimulatorClockStepBackTests implements Utilities {

	@Test
	public void smallStepBackNeverTicksBackwards() {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final LongArrayList elapsedValues = addLift(simulator);

		// The simulation is half a second ahead of the wall clock
		final long simulationMillis = System.currentTimeMillis() + MILLIS_PER_SECOND / 2;
		simulator.setCurrentMillis(simulationMillis);
		simulator.tick();

		assertNeverBackwards(elapsedValues);
		Assertions.assertEquals(simulationMillis, simulator.getCurrentMillis(), "a small step back should wait for the clock, not move the simulation back");
	}

	@Test
	public void largeStepBackResyncsInsteadOfFreezing() {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final LongArrayList elapsedValues = addLift(simulator);
		// A siding with one vehicle; it has no rail, so the tick takes it out before simulating it, and only the resync can clear it
		final Siding siding = new Siding(new Position(0, 0, 0), new Position(1, 0, 1), 10, TransportMode.TRAIN, simulator);
		final ObjectArraySet<Vehicle> vehicles = vehicles(siding);
		vehicles.add(new Vehicle(new JsonReader(new JsonObject())));
		simulator.sidings.add(siding);

		// The simulation is two hours ahead of the wall clock; waiting would freeze every vehicle and lift for two hours
		simulator.setCurrentMillis(System.currentTimeMillis() + 2 * MILLIS_PER_HOUR);
		// Seven minutes, so the two-hour step is not a whole number of in-game days
		final long dayMillis = 7 * 60 * MILLIS_PER_SECOND;
		simulator.setGameTime(dayMillis / 3, dayMillis, true);
		final long timeOfDay = timeOfDay(simulator, dayMillis);
		simulator.tick();

		assertNeverBackwards(elapsedValues);
		Assertions.assertTrue(simulator.getCurrentMillis() <= System.currentTimeMillis() + MILLIS_PER_SECOND, "the simulation clock should be back at the wall clock");
		Assertions.assertTrue(vehicles.isEmpty(), "a step back of over an hour should redeploy the vehicles, like a jump forward of over an hour");
		Assertions.assertEquals(timeOfDay, timeOfDay(simulator, dayMillis), "the in-game time of day should not change when the clock moves back");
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

	private static long timeOfDay(Simulator simulator, long dayMillis) {
		return Math.floorMod(simulator.getCurrentMillis() - simulator.getMillisOfGameMidnight(), dayMillis);
	}

	private static LongArrayList addLift(Simulator simulator) {
		final LongArrayList elapsedValues = new LongArrayList();
		simulator.lifts.add(new Lift(simulator) {
			@Override
			public void tick(long millisElapsed) {
				elapsedValues.add(millisElapsed);
			}
		});
		return elapsedValues;
	}

	private static void assertNeverBackwards(LongArrayList elapsedValues) {
		Assertions.assertFalse(elapsedValues.isEmpty(), "the simulation should still tick");
		elapsedValues.forEach(millisElapsed -> Assertions.assertTrue(millisElapsed >= 0, "ticked with " + millisElapsed + " ms"));
	}
}
