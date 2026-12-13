package org.mtr.core.path;

import javax.annotation.Nullable;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Path finding time shared by every depot and siding of one {@link org.mtr.core.simulation.Simulator} in one tick.
 * Each caller used to get its own 5 ms, so a depot with many sidings could spend about 5 ms per depot plus 10 ms per siding in a single tick.
 * Now they share one budget: work that doesn't fit continues next tick, in the same order, with the same results.
 */
public final class PathFindingBudget {

	private long budgetNanos = DEFAULT_BUDGET_NANOS;
	private LongSupplier clock = System::nanoTime;
	private long spentNanos;

	/**
	 * The same 5 ms a single caller had before.
	 */
	public static final long DEFAULT_BUDGET_NANOS = 5_000_000;

	/**
	 * Called once at the start of every simulator tick.
	 */
	public void startTick() {
		spentNanos = 0;
	}

	public boolean hasTimeLeft() {
		return spentNanos < budgetNanos;
	}

	public long getSpentNanos() {
		return spentNanos;
	}

	/**
	 * Runs {@code action} until it returns a value or this tick's budget is used up. Each run is timed and charged to the budget.
	 *
	 * @return the first value {@code action} returns, or {@code null} if the budget ran out first
	 */
	@Nullable
	public <T> T loop(Supplier<T> action) {
		while (spentNanos < budgetNanos) {
			final long startNanos = clock.getAsLong();
			final T result = action.get();
			spentNanos += Math.max(0, clock.getAsLong() - startNanos);
			if (result != null) {
				return result;
			}
		}
		return null;
	}

	/**
	 * For tests and benchmarks: replaces the clock and the budget.
	 */
	public void setClock(LongSupplier clock, long budgetNanos) {
		this.clock = clock;
		this.budgetNanos = budgetNanos;
	}
}
