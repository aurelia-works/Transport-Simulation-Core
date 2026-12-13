package org.mtr.core.data;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mtr.core.simulation.Simulator;
import org.mtr.core.tool.Angle;
import org.mtr.core.tool.Utilities;

import javax.annotation.ParametersAreNonnullByDefault;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;

/**
 * {@link Rail#tickSignalBlocks(Simulator)} only checks rails with reservations against each client, and only checks every rail
 * when a client moved or the rails were edited. Clients must still get exactly the signal block updates they got when every rail
 * ran {@link Rail#tick1(Simulator)}. A missed clearing update would leave a signal red on the client.
 */
@ParametersAreNonnullByDefault
public class SignalBlockUpdateTests {

	private static final int SEEDS = 40;
	private static final int TICKS = 250;

	@Test
	public void clientsGetTheSameUpdatesAsTickingEveryRail(@TempDir Path directory) {
		for (int seed = 0; seed < SEEDS; seed++) {
			final Random random = new Random(seed);
			final World oldWorld = new World(directory);
			final World newWorld = new World(directory);

			final int lines = 2 + random.nextInt(4);
			for (int line = 0; line < lines; line++) {
				final int segments = 4 + random.nextInt(12);
				for (int segment = 0; segment < segments; segment++) {
					final RailSpec railSpec = RailSpec.random(random, line, segment);
					oldWorld.addRail(railSpec);
					newWorld.addRail(railSpec);
				}
			}
			oldWorld.simulator.sync();
			newWorld.simulator.sync();

			final int clientCount = 1 + random.nextInt(4);
			for (int i = 0; i < clientCount; i++) {
				final Position position = randomPosition(random);
				final long radius = randomRadius(random);
				oldWorld.addClient(i, position, radius);
				newWorld.addClient(i, position, radius);
			}

			final int vehicleCount = 1 + random.nextInt(6);
			for (int tick = 0; tick < TICKS; tick++) {
				editBetweenTicks(random, oldWorld, newWorld);

				for (final Rail rail : oldWorld.simulator.rails) {
					rail.tick1(oldWorld.simulator);
				}
				Rail.tickSignalBlocks(newWorld.simulator);
				oldWorld.tick2();
				newWorld.tick2();

				// Vehicles reserve rails between the rail tick and sending the updates, like Siding.simulateTrain
				for (int vehicle = 1; vehicle <= vehicleCount; vehicle++) {
					if (random.nextInt(3) > 0) {
						final int railIndex = random.nextInt(oldWorld.railList.size());
						final Rail.BlockReservation blockReservation = Rail.BlockReservation.values()[random.nextInt(3)];
						final boolean blockedOld = oldWorld.railList.get(railIndex).isBlocked(vehicle, blockReservation);
						final boolean blockedNew = newWorld.railList.get(railIndex).isBlocked(vehicle, blockReservation);
						Assertions.assertEquals(blockedOld, blockedNew, String.format("seed %s, tick %s, isBlocked", seed, tick));
					}
				}

				Assertions.assertEquals(oldWorld.sendUpdates(), newWorld.sendUpdates(), String.format("seed %s, tick %s", seed, tick));
			}
		}
	}

	/**
	 * Changes that come from players between ticks: moving, changing the update radius, editing rails, joining and pressing a signal block button
	 */
	private static void editBetweenTicks(Random random, World oldWorld, World newWorld) {
		final int event = random.nextInt(100);
		if (event < 6) {
			final int clientIndex = random.nextInt(oldWorld.clientList.size());
			final Client client = oldWorld.clientList.get(clientIndex);
			// A player standing still still sends a data request now and then
			final Position position = event < 2 ? new Position(client.getPosition().getX(), client.getPosition().getY(), client.getPosition().getZ()) : randomPosition(random);
			final long radius = event == 5 ? randomRadius(random) : (long) client.getUpdateRadius();
			oldWorld.clientList.get(clientIndex).setPositionAndUpdateRadius(position, radius);
			newWorld.clientList.get(clientIndex).setPositionAndUpdateRadius(position, radius);
		} else if (event < 8) {
			final RailSpec railSpec = RailSpec.random(random, random.nextInt(6), random.nextInt(16));
			oldWorld.addRail(railSpec);
			newWorld.addRail(railSpec);
			oldWorld.simulator.sync();
			newWorld.simulator.sync();
		} else if (event < 9 && oldWorld.railList.size() > 1) {
			final int railIndex = random.nextInt(oldWorld.railList.size());
			oldWorld.removeRail(railIndex);
			newWorld.removeRail(railIndex);
			oldWorld.simulator.sync();
			newWorld.simulator.sync();
		} else if (event < 10 && oldWorld.clientList.size() < 4) {
			final Position position = randomPosition(random);
			final long radius = randomRadius(random);
			oldWorld.addClient(oldWorld.clientList.size(), position, radius);
			newWorld.addClient(newWorld.clientList.size(), position, radius);
		} else if (event < 12) {
			final int railIndex = random.nextInt(oldWorld.railList.size());
			final LongArrayList colors = new LongArrayList();
			if (random.nextBoolean()) {
				colors.add(1 + random.nextInt(3));
			}
			oldWorld.railList.get(railIndex).blockRail(colors);
			newWorld.railList.get(railIndex).blockRail(colors);
		}
	}

	private static Position randomPosition(Random random) {
		return new Position(random.nextInt(260) - 30, random.nextInt(5), random.nextInt(140) - 30);
	}

	private static long randomRadius(Random random) {
		return 5 + random.nextInt(150);
	}

	private static final class World {

		private final Simulator simulator;
		private final ObjectArrayList<Rail> railList = new ObjectArrayList<>();
		private final ObjectArrayList<Client> clientList = new ObjectArrayList<>();

		private World(Path directory) {
			simulator = new Simulator("test", new String[]{"test"}, directory, false);
		}

		private void addRail(RailSpec railSpec) {
			final Rail rail = railSpec.create();
			railList.add(rail);
			simulator.rails.add(rail);
		}

		private void removeRail(int railIndex) {
			simulator.rails.remove(railList.remove(railIndex));
		}

		private void addClient(int index, Position position, long radius) {
			final Client client = new Client(new UUID(0, index));
			client.setPositionAndUpdateRadius(position, radius);
			clientList.add(client);
			simulator.clients.add(client);
		}

		private void tick2() {
			for (final Rail rail : simulator.rails) {
				rail.tick2(50);
			}
		}

		/**
		 * @return every message sent to the clients this tick
		 */
		private ObjectArrayList<String> sendUpdates() {
			for (final Client client : simulator.clients) {
				client.sendUpdates(simulator);
			}
			final ObjectArrayList<String> messages = new ObjectArrayList<>();
			simulator.processMessagesS2C(queueObject -> messages.add(queueObject.key + Utilities.getJsonObjectFromData(queueObject.data)));
			return messages;
		}
	}

	/**
	 * One straight rail on a line along X. Rails next to each other share an end, so a signal block can span several of them.
	 */
	private static final class RailSpec {

		private final Position position1;
		private final Position position2;
		private final LongArrayList signalColors = new LongArrayList();

		private RailSpec(Position position1, Position position2) {
			this.position1 = position1;
			this.position2 = position2;
		}

		private static RailSpec random(Random random, int line, int segment) {
			final RailSpec railSpec = new RailSpec(new Position(segment * 16L, 0, line * 24L), new Position(segment * 16L + 16, 0, line * 24L));
			if (random.nextInt(10) < 7) {
				railSpec.signalColors.add(1 + random.nextInt(3));
				if (random.nextInt(4) == 0) {
					railSpec.signalColors.add(1 + random.nextInt(3));
				}
			}
			return railSpec;
		}

		private Rail create() {
			final Rail rail = Rail.newRail(position1, Angle.E, position2, Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(), 80, 80, false, false, true, false, true, TransportMode.TRAIN);
			final SignalModification signalModification = new SignalModification(position1, position2, false);
			signalColors.forEach(color -> signalModification.putColorToAdd((int) color));
			rail.applyModification(signalModification);
			return rail;
		}
	}
}
