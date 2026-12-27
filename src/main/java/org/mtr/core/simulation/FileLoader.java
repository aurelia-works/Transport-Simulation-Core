package org.mtr.core.simulation;

import it.unimi.dsi.fastutil.ints.IntIntImmutablePair;
import it.unimi.dsi.fastutil.objects.*;
import org.mtr.core.Main;
import org.mtr.core.serializer.MessagePackReader;
import org.mtr.core.serializer.MessagePackWriter;
import org.mtr.core.serializer.SerializedDataBaseWithId;
import org.mtr.core.tool.BulkArraySet;
import org.mtr.libraries.org.msgpack.core.*;

import javax.annotation.Nullable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Stream;

public class FileLoader<T extends SerializedDataBaseWithId> {

	/**
	 * Each file is written to a file of this name first, then moved over the real one, so a save cut off by a crash never leaves a half written file.
	 * It goes directly in the data folder, not in an id folder: older engines load every file in the id folders, but remove one here without reading it.
	 * Saved file names are hex ids and dashes, so they never end with this.
	 */
	private static final String TEMPORARY_FILE_SUFFIX = ".tmp";

	public final String key;
	private final ObjectSet<T> dataSet;
	private final Path path;
	private final boolean threadedFileLoading;
	private final Object2LongOpenHashMap<String> fileHashes = new Object2LongOpenHashMap<>();

	public FileLoader(ObjectSet<T> dataSet, Function<MessagePackReader, T> getData, Path rootPath, String key, boolean threadedFileLoading) {
		this.key = key;
		this.dataSet = dataSet;
		path = rootPath.resolve(key);
		createDirectory(path);
		this.threadedFileLoading = threadedFileLoading;
		readMessagePackFromFile(getData);
	}

	@Deprecated
	public FileLoader(ObjectSet<T> dataSet, Function<MessagePackReader, T> getData, Path rootPath, String key) {
		this(dataSet, getData, rootPath, key, false);
	}

	public IntIntImmutablePair save(boolean useReducedHash) {
		final ObjectArrayList<T> dirtyData = new ObjectArrayList<>(dataSet);
		final ObjectOpenHashSet<String> checkFilesToDelete = new ObjectOpenHashSet<>(fileHashes.keySet());

		final int filesWritten = writeDirtyDataToFile(checkFilesToDelete, dirtyData, SerializedDataBaseWithId::getHexId, useReducedHash);
		int filesDeleted = 0;

		for (final String fileName : checkFilesToDelete) {
			try {
				if (Files.deleteIfExists(path.resolve(fileName))) {
					filesDeleted++;
				}
				fileHashes.removeLong(fileName);
			} catch (Exception e) {
				// Keep the hash, so the next save tries again; otherwise the removed object comes back when the world is loaded
				Main.LOGGER.error("Couldn't delete [{}], will try again on the next save", path.resolve(fileName), e);
			}
		}

		return new IntIntImmutablePair(filesWritten, filesDeleted);
	}

	private void readMessagePackFromFile(Function<MessagePackReader, T> getData) {
		// File names are unique, so a list keeps the order without an array map's linear lookup on every put
		final ObjectArrayList<ObjectObjectImmutablePair<String, Future<T>>> futureDataList = new ObjectArrayList<>();
		final ExecutorService executorService = Executors.newCachedThreadPool();
		// Objects read from files, added to the data set all at once at the end (see BulkArraySet)
		final ObjectArrayList<T> loadedData = new ObjectArrayList<>();

		try (final Stream<Path> pathStream = Files.list(path)) {
			pathStream.forEach(idFolder -> {
				if (idFolder.getFileName().toString().endsWith(TEMPORARY_FILE_SUFFIX)) {
					// Left by a save that was cut off; the real file is complete
					deleteTemporaryFile(idFolder);
					return;
				}

				try (final Stream<Path> folderStream = Files.list(idFolder)) {
					folderStream.forEach(idFile -> {
						if (idFile.getFileName().toString().endsWith(TEMPORARY_FILE_SUFFIX)) {
							// Left by a save that was cut off, from when temporary files were next to the real ones
							deleteTemporaryFile(idFile);
							return;
						}
						final String fileName = combineAsPath(idFolder, idFile);
						if (threadedFileLoading) {
							futureDataList.add(new ObjectObjectImmutablePair<>(fileName, executorService.submit(() -> readFile(getData, idFile))));
						} else {
							processFile(loadedData, fileName, readFile(getData, idFile));
						}
					});
				} catch (Exception e) {
					Main.LOGGER.error("", e);
				}

				try {
					Files.deleteIfExists(idFolder);
					Main.LOGGER.debug("Deleted empty folder: {}", idFolder);
				} catch (DirectoryNotEmptyException ignored) {
				} catch (Exception e) {
					Main.LOGGER.error("", e);
				}
			});
		} catch (Exception e) {
			Main.LOGGER.error("", e);
		}

		futureDataList.forEach(fileNameAndFutureData -> {
			try {
				processFile(loadedData, fileNameAndFutureData.left(), fileNameAndFutureData.right().get());
			} catch (Exception e) {
				Main.LOGGER.error("", e);
			}
		});

		BulkArraySet.addAllNew(dataSet, loadedData);
	}

	private void processFile(ObjectArrayList<T> loadedData, String fileName, @Nullable T data) {
		try {
			if (data != null) {
				if (data.isValid()) {
					loadedData.add(data);
				} else {
					Main.LOGGER.warn("Skipping invalid data: {}", data);
				}
				fileHashes.put(fileName, getHash(data, true));
			}
		} catch (Exception e) {
			Main.LOGGER.error("", e);
		}
	}

	private int writeDirtyDataToFile(ObjectOpenHashSet<String> checkFilesToDelete, ObjectArrayList<T> dirtyData, Function<T, String> getFileName, boolean useReducedHash) {
		int filesWritten = 0;
		// One packer for the whole save: a new packer allocates a fresh buffer for every object, which was most of the autosave's cost.
		// It holds no file or other resource, so it is not closed.
		final MessageBufferPacker messageBufferPacker = MessagePack.newDefaultBufferPacker();
		for (final T data : dirtyData) {
			if (data != null && data.isValid()) {
				final String fileName = getFileName.apply(data);
				final String parentFolderName = getParent(fileName);
				final String parentAndFileName = combineAsPath(parentFolderName, fileName);
				// Never delete the file of an object that is still in the data set, even if it couldn't be serialized
				checkFilesToDelete.remove(parentAndFileName);
				final byte[] bytes = pack(messageBufferPacker, data, useReducedHash);

				if (bytes == null) {
					// Keep the file and its hash as they are, so the next save tries again
					continue;
				}

				final long hash = hash(bytes);

				if (!fileHashes.containsKey(parentAndFileName) || hash != fileHashes.getLong(parentAndFileName)) {
					createDirectory(path.resolve(parentFolderName));

					// Write exactly the bytes that were hashed. Record the hash only once the file is in place, so a failed write is tried again on the next save.
					if (writeFile(path.resolve(parentAndFileName), bytes)) {
						fileHashes.put(parentAndFileName, hash);
						filesWritten++;
					}
				}
			}
		}

		return filesWritten;
	}

	/**
	 * Writes the bytes to a temporary file, then moves it over the file, so the file holds either its old bytes or all of the new ones.
	 * Windows refuses the move while another program (a backup, a virus scanner) is reading either file. Then the bytes are written into the file itself, or the last
	 * save when the world closes would lose the edit.
	 * There is no {@code fsync}: a crash or a killed game keeps every file that was moved, as the system writes it out later. Only a power loss soon after a save can lose
	 * that save, as before, and an {@code fsync} for each file would stall the server tick for every file written.
	 *
	 * @return whether the file now holds the bytes
	 */
	private boolean writeFile(Path file, byte[] bytes) {
		final Path temporaryFile = path.resolve(file.getFileName() + TEMPORARY_FILE_SUFFIX);
		try {
			Files.write(temporaryFile, bytes);
			try {
				Files.move(temporaryFile, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(temporaryFile, file, StandardCopyOption.REPLACE_EXISTING);
			} catch (FileSystemException e) {
				overwriteFile(file, bytes);
				deleteTemporaryFile(temporaryFile);
			}
			return true;
		} catch (Exception e) {
			Main.LOGGER.error("Couldn't save [{}], will try again on the next save", file, e);
			deleteTemporaryFile(temporaryFile);
			return false;
		}
	}

	/**
	 * Writes the bytes into the file itself. If that fails (another program locked the file, the disk is full), the file keeps or gets back its old bytes.
	 */
	private static void overwriteFile(Path file, byte[] bytes) throws IOException {
		final byte[] oldBytes = Files.exists(file) ? Files.readAllBytes(file) : null;
		try {
			writeInPlace(file, bytes);
		} catch (IOException e) {
			try {
				if (oldBytes == null) {
					Files.deleteIfExists(file);
				} else {
					writeInPlace(file, oldBytes);
				}
			} catch (IOException restoreException) {
				e.addSuppressed(restoreException);
			}
			throw e;
		}
	}

	/**
	 * The file is never emptied first, unlike {@link Files#write}: that would lose the object if the write then fails. Readers ignore bytes after the object.
	 */
	private static void writeInPlace(Path file, byte[] bytes) throws IOException {
		try (final SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.WRITE, StandardOpenOption.CREATE)) {
			final ByteBuffer byteBuffer = ByteBuffer.wrap(bytes);
			while (byteBuffer.hasRemaining()) {
				channel.write(byteBuffer);
			}
			channel.truncate(bytes.length);
		}
	}

	private static void deleteTemporaryFile(Path temporaryFile) {
		try {
			Files.deleteIfExists(temporaryFile);
		} catch (Exception e) {
			Main.LOGGER.error("", e);
		}
	}

	@Nullable
	private static <T extends SerializedDataBaseWithId> T readFile(Function<MessagePackReader, T> getData, Path idFile) {
		try (final InputStream inputStream = Files.newInputStream(idFile)) {
			try (final MessageUnpacker messageUnpacker = MessagePack.newDefaultUnpacker(inputStream)) {
				return getData.apply(new MessagePackReader(messageUnpacker));
			} catch (Exception e) {
				Main.LOGGER.error("", e);
				if (e instanceof MessageTypeException) {
					Main.LOGGER.info("Deleting file with parsing error [{}]", idFile);
					Files.deleteIfExists(idFile);
				}
			}
		} catch (Exception e) {
			Main.LOGGER.error("", e);
		}
		return null;
	}

	private static String getParent(String fileName) {
		return fileName.substring(Math.max(0, fileName.length() - 2));
	}

	private static String combineAsPath(Path parentFolderPath, Path filePath) {
		return combineAsPath(parentFolderPath.getFileName().toString(), filePath.getFileName().toString());
	}

	private static String combineAsPath(String parentFolderName, String fileName) {
		return parentFolderName + "/" + fileName;
	}

	/**
	 * 64-bit FNV-1a. An edit whose hash equals the saved one is never written, and {@link java.util.Arrays#hashCode(byte[])} is the same for "Platform 1a" and "Platform 2B".
	 */
	private static long hash(byte[] bytes) {
		long hash = 0xCBF29CE484222325L;
		for (final byte value : bytes) {
			hash = (hash ^ (value & 0xFF)) * 0x100000001B3L;
		}
		return hash;
	}

	private static long getHash(SerializedDataBaseWithId data, boolean useReducedHash) {
		try (final MessageBufferPacker messageBufferPacker = MessagePack.newDefaultBufferPacker()) {
			final byte[] bytes = pack(messageBufferPacker, data, useReducedHash);
			return bytes == null ? 0 : hash(bytes);
		} catch (Exception e) {
			Main.LOGGER.error("", e);
			return 0;
		}
	}

	/**
	 * Serializes one object into the packer, which is cleared first, and returns the bytes, or {@code null} if serializing failed.
	 */
	@Nullable
	private static byte[] pack(MessageBufferPacker messageBufferPacker, SerializedDataBaseWithId data, boolean useReducedHash) {
		try {
			messageBufferPacker.clear();
			packMessage(messageBufferPacker, data, useReducedHash);
			return messageBufferPacker.toByteArray();
		} catch (Exception e) {
			Main.LOGGER.error("", e);
			return null;
		}
	}

	private static void packMessage(MessagePacker messagePacker, SerializedDataBaseWithId data, boolean useReducedHash) {
		final MessagePackWriter messagePackWriter = new MessagePackWriter(messagePacker);
		if (useReducedHash) {
			data.serializeData(messagePackWriter);
		} else {
			data.serializeFullData(messagePackWriter);
		}
		messagePackWriter.serialize();
	}

	private static void createDirectory(Path path) {
		if (!Files.exists(path)) {
			try {
				Files.createDirectories(path);
			} catch (Exception e) {
				Main.LOGGER.error("", e);
			}
		}
	}
}
