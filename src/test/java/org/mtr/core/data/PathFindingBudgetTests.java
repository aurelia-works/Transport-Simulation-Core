package org.mtr.core.data;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.serializer.JsonWriter;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;

import javax.annotation.ParametersAreNonnullByDefault;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

/**
 * Path finding used to get 5 ms per depot plus 5 ms twice per siding in every tick, so generating a depot with many sidings could take about 100 ms in one tick.
 * All callers now share one budget per tick. Generation must still finish, with the same paths, and no tick may run more path finding than the budget allows.
 * Time comes from a fake clock that moves one step per read, so the test doesn't depend on how fast the machine is. Path finding steps are counted separately,
 * by counting rail lookups, so a caller that skips the budget is caught too.
 */
@ParametersAreNonnullByDefault
public class PathFindingBudgetTests {

	private static final int SIDINGS = 8;
	private static final int LINE_RAILS = 30;
	private static final long NANOS_PER_CLOCK_READ = 1000;
	private static final int STEPS_PER_TICK = 10;

	@Test
	public void sharedBudgetGivesTheSamePaths() throws IOException {
		final Path root1 = Files.createTempDirectory("tsc-path-budget-unlimited");
		final Path root2 = Files.createTempDirectory("tsc-path-budget-limited");
		try {
			// Reference: with no limit, the depot and then its sidings finish in the first tick, as they did before on a network this small
			final long[] unlimitedSteps = {0};
			final Simulator unlimited = createNetwork(root1, unlimitedSteps);
			unlimited.pathFindingBudget.setClock(fakeClock(), Long.MAX_VALUE);
			Depot.generateDepots(unlimited, new ObjectArrayList<>(unlimited.depots));
			unlimited.tick();
			Assertions.assertEquals(Depot.GeneratedStatus.SUCCESSFUL, getDepot(unlimited).getLastGeneratedStatus(), "The depot and its sidings should finish in one tick");
			final String expected = paths(unlimited);

			// Limited: each step is charged one clock step, so at most STEPS_PER_TICK steps fit in a tick
			final long[] limitedSteps = {0};
			final Simulator limited = createNetwork(root2, limitedSteps);
			limited.pathFindingBudget.setClock(fakeClock(), STEPS_PER_TICK * NANOS_PER_CLOCK_READ);
			Depot.generateDepots(limited, new ObjectArrayList<>(limited.depots));
			int ticks = 0;
			long maxStepsInOneTick = 0;
			while (getDepot(limited).getLastGeneratedStatus() != Depot.GeneratedStatus.SUCCESSFUL) {
				final long stepsBefore = limitedSteps[0];
				limited.tick();
				maxStepsInOneTick = Math.max(maxStepsInOneTick, limitedSteps[0] - stepsBefore);
				ticks++;
				Assertions.assertTrue(ticks <= unlimitedSteps[0], "Path generation never finished");
			}

			Assertions.assertTrue(maxStepsInOneTick <= STEPS_PER_TICK, String.format("One tick ran %s path finding steps, over the budget of %s (%s steps in all)", maxStepsInOneTick, STEPS_PER_TICK, unlimitedSteps[0]));
			Assertions.assertEquals(unlimitedSteps[0], limitedSteps[0], "Spreading the work over ticks should not change the search");
			Assertions.assertTrue(ticks >= unlimitedSteps[0] / STEPS_PER_TICK, String.format("%s steps can't fit in %s ticks", unlimitedSteps[0], ticks));
			Assertions.assertEquals(expected, paths(limited));
		} finally {
			deleteDirectory(root1);
			deleteDirectory(root2);
		}
	}

	/**
	 * A clock that moves one step every time it is read
	 */
	private static LongSupplier fakeClock() {
		final long[] nanos = {0};
		return () -> nanos[0] += NANOS_PER_CLOCK_READ;
	}

	private static Depot getDepot(Simulator simulator) {
		return simulator.depots.iterator().next();
	}

	/**
	 * A straight line: sidings one after another inside a depot, then plain rails, then two platforms with a rail between them.
	 * The depot's route runs from the first platform to the second, and every siding needs a path to the first platform and back from the second.
	 */
	private static Simulator createNetwork(Path root, long[] steps) {
		final Simulator simulator = new Simulator("world", new String[]{"world"}, root, false);
		final ObjectArrayList<String> styles = new ObjectArrayList<>();
		long x = 0;

		for (int i = 0; i < SIDINGS; i++) {
			simulator.rails.add(Rail.newSidingRail(position(x), Angle.E, position(x + 20), Angle.W, Rail.Shape.QUADRATIC, 0, styles, TransportMode.TRAIN));
			final JsonObject sidingObject = savedRail(100 + i, x);
			sidingObject.addProperty("railLength", 20);
			simulator.sidings.add(new Siding(new JsonReader(sidingObject), simulator));
			x += 20;
		}
		final long depotEnd = x;

		for (int i = 0; i < LINE_RAILS; i++) {
			simulator.rails.add(Rail.newRail(position(x), Angle.E, position(x + 20), Angle.W, Rail.Shape.QUADRATIC, 0, styles, 80, 80, false, false, true, false, false, TransportMode.TRAIN));
			x += 20;
		}

		final JsonObject routeObject = new JsonObject();
		routeObject.addProperty("id", 1);
		routeObject.addProperty("transportMode", "TRAIN");
		routeObject.addProperty("name", "Line");
		final JsonArray routePlatformData = new JsonArray();
		for (int i = 0; i < 2; i++) {
			simulator.rails.add(Rail.newPlatformRail(position(x), Angle.E, position(x + 20), Angle.W, Rail.Shape.QUADRATIC, 0, styles, TransportMode.TRAIN));
			simulator.platforms.add(new Platform(new JsonReader(savedRail(10 + i, x)), simulator));
			final JsonObject routePlatform = new JsonObject();
			routePlatform.addProperty("platformId", 10 + i);
			routePlatformData.add(routePlatform);
			x += 20;
			if (i == 0) {
				simulator.rails.add(Rail.newRail(position(x), Angle.E, position(x + 20), Angle.W, Rail.Shape.QUADRATIC, 0, styles, 80, 80, false, false, true, false, false, TransportMode.TRAIN));
				x += 20;
			}
		}
		routeObject.add("routePlatformData", routePlatformData);
		simulator.routes.add(new Route(new JsonReader(routeObject), simulator));

		final JsonObject depotObject = new JsonObject();
		depotObject.addProperty("id", 2);
		depotObject.addProperty("transportMode", "TRAIN");
		depotObject.addProperty("name", "Depot");
		depotObject.add("position1", positionObject(-10, -5, -10));
		depotObject.add("position2", positionObject(depotEnd + 5, 5, 10));
		final JsonArray routeIds = new JsonArray();
		routeIds.add(1);
		depotObject.add("routeIds", routeIds);
		simulator.depots.add(new Depot(new JsonReader(depotObject), simulator));

		simulator.sync();
		simulator.depots.forEach(Depot::init);
		Assertions.assertEquals(SIDINGS, getDepot(simulator).savedRails.size());
		// Count path finding steps without relying on the budget: each step looks up the rails at one node
		simulator.positionsToRail.replaceAll((position, connections) -> new CountingConnections(connections, steps));
		return simulator;
	}

	/**
	 * The depot's main route and every siding's paths to and from it
	 */
	private static String paths(Simulator simulator) {
		final StringBuilder stringBuilder = new StringBuilder();
		final JsonObject depotObject = new JsonObject();
		simulator.depots.iterator().next().serializeFullData(new JsonWriter(depotObject));
		stringBuilder.append(depotObject.get("path")).append('\n');
		simulator.sidings.stream().sorted(Comparator.comparing(NameColorDataBase::getId)).forEach(siding -> {
			final JsonObject sidingObject = new JsonObject();
			siding.serializeFullData(new JsonWriter(sidingObject));
			Assertions.assertFalse(sidingObject.getAsJsonArray("pathSidingToMainRoute").isEmpty());
			Assertions.assertFalse(sidingObject.getAsJsonArray("pathMainRouteToSiding").isEmpty());
			stringBuilder.append(sidingObject.get("pathSidingToMainRoute")).append('\n').append(sidingObject.get("pathMainRouteToSiding")).append('\n');
		});
		return stringBuilder.toString();
	}

	/**
	 * Fixed ids, so both networks give the same paths
	 */
	private static JsonObject savedRail(long id, long x) {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("id", id);
		jsonObject.addProperty("transportMode", "TRAIN");
		jsonObject.addProperty("name", String.valueOf(id));
		jsonObject.add("position1", positionObject(x, 0, 0));
		jsonObject.add("position2", positionObject(x + 20, 0, 0));
		return jsonObject;
	}

	private static Position position(long x) {
		return new Position(x, 0, 0);
	}

	private static JsonObject positionObject(long x, long y, long z) {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("x", x);
		jsonObject.addProperty("y", y);
		jsonObject.addProperty("z", z);
		return jsonObject;
	}

	private static final class CountingConnections extends Object2ObjectOpenHashMap<Position, Rail> {

		private final long[] steps;

		private CountingConnections(Object2ObjectOpenHashMap<Position, Rail> connections, long[] steps) {
			super(connections);
			this.steps = steps;
		}

		@Override
		public void forEach(BiConsumer<? super Position, ? super Rail> consumer) {
			steps[0]++;
			super.forEach(consumer);
		}
	}

	private static void deleteDirectory(Path root) throws IOException {
		try (final Stream<Path> stream = Files.walk(root)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		}
	}
}
