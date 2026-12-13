package org.mtr.core.data;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Utilities;

/**
 * When the wall clock was set back (a manual clock change, an NTP correction or a restored virtual machine),
 * the simulation used to tick with a negative elapsed time, moving vehicles and lifts backwards.
 */
public final class SimulatorClockStepBackTests implements Utilities {

	@Test
	public void clockSetBackNeverTicksBackwards() {
		final Simulator simulator = TestUtilities.getDefaultSimulator();
		final LongArrayList elapsedValues = new LongArrayList();
		simulator.lifts.add(new Lift(simulator) {
			@Override
			public void tick(long millisElapsed) {
				elapsedValues.add(millisElapsed);
			}
		});

		// The simulation is a minute ahead of the wall clock
		final long simulationMillis = System.currentTimeMillis() + MILLIS_PER_MINUTE;
		simulator.setCurrentMillis(simulationMillis);
		simulator.tick();

		Assertions.assertFalse(elapsedValues.isEmpty(), "the simulation should still tick");
		elapsedValues.forEach(millisElapsed -> Assertions.assertTrue(millisElapsed >= 0, "ticked with " + millisElapsed + " ms"));
		Assertions.assertEquals(simulationMillis, simulator.getCurrentMillis(), "the simulation clock went backwards");
	}
}
