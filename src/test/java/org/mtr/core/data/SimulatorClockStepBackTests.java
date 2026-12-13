package org.mtr.core.data;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;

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

		// The simulation is an hour ahead of the wall clock; waiting would freeze every vehicle and lift for an hour
		simulator.setCurrentMillis(System.currentTimeMillis() + MILLIS_PER_HOUR);
		simulator.tick();

		assertNeverBackwards(elapsedValues);
		Assertions.assertTrue(simulator.getCurrentMillis() <= System.currentTimeMillis() + MILLIS_PER_SECOND, "the simulation clock should be back at the wall clock");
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
