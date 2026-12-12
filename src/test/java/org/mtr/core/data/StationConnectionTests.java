package org.mtr.core.data;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class StationConnectionTests {

	@Test
	void syncKeepsTheOldTransferGraphAndStationOrderWhenAStationMoves() {
		final Data data = new Data() {};
		final Station hall = add(data, "Hall", 10, 10, 10, -10, -10, -10);
		final Station touching = add(data, "Touching", 10, 10, 10, 20, 20, 20);
		final Station inside = add(data, "Inside", 2, 2, 2, 3, 3, 3);
		final Station above = add(data, "Above", 0, 11, 0, 5, 14, 5);
		final Station crossing = add(data, "Crossing", -20, -2, -2, 20, 2, 2);
		final Station far = add(data, "Far", -400, 0, 0, -350, 1, 1);
		final Station incomplete = add(data, "Incomplete", 0, 0, 0, 0, 0, 0);
		incomplete.setCorners(null, null);
		final ArrayList<Station> order = new ArrayList<>(data.stations);
		assertGraph(data, order);
		assertTrue(hall.connectedStations.contains(touching));
		assertTrue(hall.connectedStations.contains(inside));
		assertFalse(hall.connectedStations.contains(above));
		assertFalse(hall.connectedStations.contains(crossing), "intersecting requires a corner, not just overlapping bounds");

		// Rebuild along Z, keeping a shared boundary and clearing the old transfer on both ends.
		far.setCorners(new Position(20, 20, 800), new Position(10, 10, 700));
		touching.setCorners(new Position(10, 10, 700), new Position(20, 20, 690));
		inside.setCorners(null, null);
		assertGraph(data, order);
		assertTrue(touching.connectedStations.contains(far));
		assertTrue(inside.connectedStations.isEmpty());
	}

	private static Station add(Data data, String name, int x1, int y1, int z1, int x2, int y2, int z2) {
		final Station station = new Station(data);
		station.setName(name);
		station.setCorners(new Position(x1, y1, z1), new Position(x2, y2, z2));
		data.stations.add(station);
		return station;
	}

	private static void assertGraph(Data data, ArrayList<Station> order) {
		data.sync();
		assertEquals(order, new ArrayList<>(data.stations));
		for (final Station from : order) {
			for (final Station to : order) {
				assertEquals(from != to && from.intersecting(to), from.connectedStations.contains(to), from.getName() + " to " + to.getName());
			}
		}
	}
}
