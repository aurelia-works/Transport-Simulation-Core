package org.mtr.core.data;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.serializer.JsonReader;
import org.mtr.core.serializer.MessagePackReader;
import org.mtr.libraries.org.msgpack.core.MessageBufferPacker;
import org.mtr.libraries.org.msgpack.core.MessagePack;
import org.mtr.libraries.org.msgpack.core.MessageUnpacker;

import java.io.IOException;

/**
 * Saved data written by other tools can store a whole number as an integer where a decimal is expected.
 * The JSON reader accepted it, but the MessagePack reader used to fall back to the default value.
 */
public final class MessagePackIntegerDoubleTests {

	@Test
	public void integerReadsAsDouble() throws IOException {
		final JsonObject jsonObject = new JsonObject();
		jsonObject.addProperty("vehicleId", "test");
		jsonObject.addProperty("length", 20);
		jsonObject.addProperty("width", 2.5);
		jsonObject.addProperty("bogie1Position", -7);
		jsonObject.addProperty("bogie2Position", 7);
		final VehicleCar fromJson = new VehicleCar(new JsonReader(jsonObject));

		try (final MessageBufferPacker messageBufferPacker = MessagePack.newDefaultBufferPacker()) {
			messageBufferPacker.packMapHeader(5);
			messageBufferPacker.packString("vehicleId").packString("test");
			messageBufferPacker.packString("length").packInt(20);
			messageBufferPacker.packString("width").packDouble(2.5);
			messageBufferPacker.packString("bogie1Position").packInt(-7);
			messageBufferPacker.packString("bogie2Position").packLong(7);
			try (final MessageUnpacker messageUnpacker = MessagePack.newDefaultUnpacker(messageBufferPacker.toByteArray())) {
				final VehicleCar fromMessagePack = new VehicleCar(new MessagePackReader(messageUnpacker));
				Assertions.assertEquals(20, fromMessagePack.getLength());
				TestUtilities.compareObjects(fromJson, fromMessagePack);
			}
		}
	}
}
