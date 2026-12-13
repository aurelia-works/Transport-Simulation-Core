package org.mtr.core.data;

import it.unimi.dsi.fastutil.longs.Long2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.longs.LongAVLTreeSet;
import it.unimi.dsi.fastutil.objects.Object2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectAVLTreeSet;
import org.mtr.core.generated.data.ClientSchema;
import org.mtr.core.operation.PlayerPresentResponse;
import org.mtr.core.operation.VehicleLiftResponse;
import org.mtr.core.operation.VehicleUpdate;
import org.mtr.core.serializer.ReaderBase;
import org.mtr.core.serializer.SerializedDataBase;
import org.mtr.core.servlet.OperationProcessor;
import org.mtr.core.simulation.Simulator;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public class Client extends ClientSchema {

	public final UUID uuid;

	private final LongAVLTreeSet existingVehicleIds = new LongAVLTreeSet();
	private final LongAVLTreeSet keepVehicleIds = new LongAVLTreeSet();
	private final Long2ObjectAVLTreeMap<VehicleUpdate> vehicleUpdates = new Long2ObjectAVLTreeMap<>();

	private final LongAVLTreeSet existingLiftIds = new LongAVLTreeSet();
	private final LongAVLTreeSet keepLiftIds = new LongAVLTreeSet();
	private final Long2ObjectAVLTreeMap<Lift> liftUpdates = new Long2ObjectAVLTreeMap<>();

	private final ObjectAVLTreeSet<String> existingRailIds = new ObjectAVLTreeSet<>();
	private final ObjectAVLTreeSet<String> keepRailIds = new ObjectAVLTreeSet<>();
	private final Object2ObjectAVLTreeMap<String, Rail> signalBlockUpdates = new Object2ObjectAVLTreeMap<>();

	/**
	 * Set by {@link #updateRails(Data, ObjectArrayList)} when the client still has the same rails near it as last tick,
	 * so {@link #existingRailIds} is still right and only {@link #signalBlockUpdates} has to be sent
	 */
	private boolean sameRailsNearby;
	/**
	 * What the rails near the client were last worked out from
	 */
	private boolean checkedRails;
	private long checkedX;
	private long checkedY;
	private long checkedZ;
	private double checkedRadius;
	private long checkedSyncCount;
	private int checkedRailCount;

	public Client(UUID uuid) {
		super(uuid.toString());
		this.uuid = uuid;
	}

	public Client(ReaderBase readerBase) {
		super(readerBase);
		updateData(readerBase);
		uuid = UUID.fromString(clientId);
	}

	@Override
	protected Position getDefaultPosition() {
		return new Position(0, 0, 0);
	}

	public Position getPosition() {
		return position;
	}

	public double getUpdateRadius() {
		return updateRadius;
	}

	public void setPositionAndUpdateRadius(Position position, long updateRadius) {
		this.position = position;
		this.updateRadius = updateRadius;
	}

	public void sendUpdates(Simulator simulator) {
		final VehicleLiftResponse vehicleLiftResponse = new VehicleLiftResponse(uuid, simulator);
		final boolean hasUpdate1 = process(vehicleUpdates, existingVehicleIds, keepVehicleIds, vehicleLiftResponse::addVehicleToUpdate, vehicleLiftResponse::addVehicleToKeep);
		final boolean hasUpdate2 = process(liftUpdates, existingLiftIds, keepLiftIds, vehicleLiftResponse::addLiftToUpdate, vehicleLiftResponse::addLiftToKeep);
		final boolean hasUpdate3 = sameRailsNearby ? sendSignalBlockUpdates(vehicleLiftResponse) : process(signalBlockUpdates, existingRailIds, keepRailIds, vehicleLiftResponse::addSignalBlockUpdate, railId -> {
		});
		sameRailsNearby = false;

		if (hasUpdate1 || hasUpdate2 || hasUpdate3) {
			simulator.sendMessageS2C(OperationProcessor.VEHICLES_LIFTS, vehicleLiftResponse, playerPresentResponse -> playerPresentResponse.verify(simulator, uuid), PlayerPresentResponse.class);
		}
	}

	public void update(Vehicle vehicle, boolean needsUpdate, int pathUpdateIndex) {
		final long vehicleId = vehicle.getId();
		if (needsUpdate || !existingVehicleIds.contains(vehicleId)) {
			vehicleUpdates.put(vehicleId, new VehicleUpdate(vehicle, vehicle.vehicleExtraData.copy(pathUpdateIndex)));
			keepVehicleIds.remove(vehicleId);
		} else if (!vehicleUpdates.containsKey(vehicleId)) {
			keepVehicleIds.add(vehicleId);
		}
	}

	public void update(Lift lift, boolean needsUpdate) {
		final long liftId = lift.getId();
		if (needsUpdate || !existingLiftIds.contains(liftId)) {
			liftUpdates.put(liftId, lift);
			keepLiftIds.remove(liftId);
		} else if (!liftUpdates.containsKey(liftId)) {
			keepLiftIds.add(liftId);
		}
	}

	public void update(Rail rail, boolean needsUpdate) {
		final String railId = rail.getHexId();
		if (needsUpdate || !existingRailIds.contains(railId)) {
			signalBlockUpdates.put(railId, rail);
			keepRailIds.remove(railId);
		} else if (!signalBlockUpdates.containsKey(railId)) {
			keepRailIds.add(railId);
		}
	}

	/**
	 * Does what {@link Rail#tick1(Simulator)} for every rail does for this client. When the client hasn't moved and the rails weren't edited,
	 * the rails near it are the same as last tick, so only the rails whose reservations changed can have something to send.
	 */
	void updateRails(Data data, ObjectArrayList<Rail> changedRails) {
		final Position position = getPosition();
		final double radius = getUpdateRadius();
		final long syncCount = data.getSyncCount();
		final int railCount = data.rails.size();
		sameRailsNearby = checkedRails && position.getX() == checkedX && position.getY() == checkedY && position.getZ() == checkedZ && radius == checkedRadius && syncCount == checkedSyncCount && railCount == checkedRailCount;

		if (sameRailsNearby) {
			for (final Rail rail : changedRails) {
				if (rail.closeTo(position, radius)) {
					update(rail, true);
				}
			}
		} else {
			for (final Rail rail : data.rails) {
				if (rail.closeTo(position, radius)) {
					update(rail, rail.getReservationsChanged());
				}
			}
			checkedRails = true;
			checkedX = position.getX();
			checkedY = position.getY();
			checkedZ = position.getZ();
			checkedRadius = radius;
			checkedSyncCount = syncCount;
			checkedRailCount = railCount;
		}
	}

	/**
	 * Sends the changed rails when the client still has the same rails near it. {@link #existingRailIds} stays as it is,
	 * which is what {@link #process} would leave it as.
	 *
	 * @return whether there was anything to send
	 */
	private boolean sendSignalBlockUpdates(VehicleLiftResponse vehicleLiftResponse) {
		for (final Rail rail : signalBlockUpdates.values()) {
			vehicleLiftResponse.addSignalBlockUpdate(rail);
		}
		final boolean hasUpdate = !signalBlockUpdates.isEmpty();
		signalBlockUpdates.clear();
		keepRailIds.clear();
		return hasUpdate;
	}

	private static <T, U extends SerializedDataBase> boolean process(Map<T, U> dataUpdates, Set<T> existingIds, Set<T> keepIds, Consumer<U> addDataToUpdate, Consumer<T> addDataToKeep) {
		dataUpdates.forEach((id, data) -> {
			addDataToUpdate.accept(data);
			existingIds.remove(id);
		});

		keepIds.forEach(id -> {
			addDataToKeep.accept(id);
			existingIds.remove(id);
		});

		// Has data to remove or has data to update
		final boolean hasUpdate = !existingIds.isEmpty() || !dataUpdates.isEmpty();

		existingIds.clear();
		existingIds.addAll(dataUpdates.keySet());
		existingIds.addAll(keepIds);

		dataUpdates.clear();
		keepIds.clear();
		return hasUpdate;
	}
}
