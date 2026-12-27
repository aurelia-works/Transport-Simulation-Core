package org.mtr.core.data;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mtr.core.simulation.FileLoader;
import org.mtr.core.tool.Angle;

import javax.annotation.Nullable;
import javax.annotation.ParametersAreNonnullByDefault;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * A save that fails must not lose the edit, and a save that was cut off must not corrupt the world.
 * A directory in the way of a file stands in for a file that Windows has locked (antivirus, OneDrive) or a full disk.
 */
@ParametersAreNonnullByDefault
public class SaveFailureTests {

	private static final String KEY = "rails";

	/**
	 * A failed write must be tried again on the next save, even though the object didn't change again.
	 */
	@Test
	public void failedWriteIsRetried() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-write");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);
			rails.add(rail("original"));
			fileLoader.save(true);
			final Path file = file(root, rails.iterator().next());

			rails.clear();
			rails.add(rail("edited"));
			blockFile(file);
			fileLoader.save(true);
			unblockFile(file, null);
			fileLoader.save(true);

			Assertions.assertEquals("edited", loadOnlyRail(root).getStyles().get(0), "The edit should be saved once the file can be written again");
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * The change check compares hashes. These pairs have the same 32-bit {@code Arrays.hashCode}, so the edit was never saved, not even when the world closed.
	 */
	@Test
	public void editsWithTheSameJavaHashAreSaved() throws IOException {
		for (final String[] edit : new String[][]{{"Aa", "BB"}, {"Platform 1a", "Platform 2B"}}) {
			final Path root = Files.createTempDirectory("tsc-save-hash");
			try {
				final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
				final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);
				rails.add(rail(edit[0]));
				fileLoader.save(true);
				rails.clear();
				rails.add(rail(edit[1]));
				fileLoader.save(true);
				Assertions.assertEquals(edit[1], loadOnlyRail(root).getStyles().get(0));
			} finally {
				deleteDirectory(root);
			}
		}
	}

	/**
	 * A failed delete must be tried again on the next save, or the removed object comes back when the world is loaded.
	 */
	@Test
	public void failedDeleteIsRetried() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-delete");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);
			rails.add(rail("original"));
			fileLoader.save(true);
			final Path file = file(root, rails.iterator().next());
			final byte[] bytes = Files.readAllBytes(file);

			rails.clear();
			blockFile(file);
			fileLoader.save(true);
			unblockFile(file, bytes);
			fileLoader.save(true);

			Assertions.assertFalse(Files.exists(file), "The removed rail's file should be deleted once it can be");
			final ObjectArraySet<Rail> loaded = new ObjectArraySet<>();
			new FileLoader<>(loaded, Rail::new, root, KEY, false);
			Assertions.assertTrue(loaded.isEmpty(), "A removed rail should not come back");
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * A save cut off by a crash or power loss can leave a temporary file next to the real one. Loading must ignore it and remove it.
	 */
	@Test
	public void leftoverTemporaryFileIsIgnored() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-temporary");
		final Path otherRoot = Files.createTempDirectory("tsc-save-failure-temporary-other");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			rails.add(rail("original"));
			new FileLoader<>(rails, Rail::new, root, KEY, false).save(true);
			final Path file = file(root, rails.iterator().next());

			// The bytes of a newer version that never replaced the real file
			final ObjectArraySet<Rail> otherRails = new ObjectArraySet<>();
			otherRails.add(rail("edited"));
			new FileLoader<>(otherRails, Rail::new, otherRoot, KEY, false).save(true);
			final Path temporaryFile = file.resolveSibling(file.getFileName() + ".tmp");
			Files.write(temporaryFile, Files.readAllBytes(file(otherRoot, otherRails.iterator().next())));

			Assertions.assertEquals("original", loadOnlyRail(root).getStyles().get(0), "The real file should be loaded, not the temporary one");
			Assertions.assertFalse(Files.exists(temporaryFile), "The temporary file should be removed on load");
		} finally {
			deleteDirectory(root);
			deleteDirectory(otherRoot);
		}
	}

	/**
	 * Windows refuses to replace a file that another program (a backup, a virus scanner) is reading, but still lets it be written.
	 * The last save when the world closes has no next save to try again, so the edit must be saved while the file is being read.
	 */
	@Test
	public void editIsSavedWhileTheFileIsBeingRead() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-read");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);
			rails.add(rail("a much longer original style"));
			fileLoader.save(true);

			try (final FileInputStream ignored = new FileInputStream(file(root, rails.iterator().next()).toFile())) {
				rails.clear();
				rails.add(rail("edited"));
				fileLoader.save(true);
			}

			Assertions.assertEquals("edited", loadOnlyRail(root).getStyles().get(0), "The edit should be saved while another program reads the file");
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * Windows refuses both the move and the write while another program has locked the file's bytes. The save fails, but must not empty the file:
	 * if the game closes now, or the edit is undone, nothing writes the object again. (Other systems don't enforce the lock, so there the edit is saved.)
	 */
	@Test
	public void failedWriteKeepsTheOldFile() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-lock");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);
			rails.add(rail("original"));
			fileLoader.save(true);
			final Path file = file(root, rails.iterator().next());

			try (final FileChannel fileChannel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE); final FileLock ignored = fileChannel.lock()) {
				rails.clear();
				rails.add(rail("edited"));
				fileLoader.save(true);
			}

			Assertions.assertTrue(Files.size(file) > 0, "A failed save must not empty the file");
			loadOnlyRail(root);
			fileLoader.save(true);
			Assertions.assertEquals("edited", loadOnlyRail(root).getStyles().get(0), "The edit should be saved once the lock is gone");
		} finally {
			deleteDirectory(root);
		}
	}

	/**
	 * Engines from before the temporary files read every file in the id folders, so after going back to one, a temporary file left there by a crash would be
	 * loaded as a second, possibly cut off, object. A file directly in the data folder is removed by them without being read.
	 */
	@Test
	public void temporaryFileIsNotInAnIdFolder() throws IOException {
		final Path root = Files.createTempDirectory("tsc-save-failure-folder");
		try {
			final ObjectArraySet<Rail> rails = new ObjectArraySet<>();
			rails.add(rail("original"));
			final String hexId = rails.iterator().next().getHexId();
			final Path dataFolder = root.resolve(KEY);
			final Path temporaryFile = dataFolder.resolve(hexId + ".tmp");
			final FileLoader<Rail> fileLoader = new FileLoader<>(rails, Rail::new, root, KEY, false);

			// A directory in the way of the temporary file makes the write fail, which shows where that file goes
			Files.createDirectory(temporaryFile);
			fileLoader.save(true);
			Assertions.assertFalse(Files.exists(dataFolder.resolve(hexId.substring(hexId.length() - 2)).resolve(hexId)), "The temporary file should be written directly in the data folder");
			Files.deleteIfExists(temporaryFile);
			fileLoader.save(true);

			// Left by a crash
			Files.write(temporaryFile, new byte[]{1});
			Assertions.assertEquals("original", loadOnlyRail(root).getStyles().get(0));
			Assertions.assertFalse(Files.exists(temporaryFile), "The temporary file should be removed on load");
		} finally {
			deleteDirectory(root);
		}
	}

	private static Rail rail(String style) {
		return Rail.newRail(new Position(0, 64, 5), Angle.E, new Position(20, 64, 5), Angle.W, Rail.Shape.QUADRATIC, 0, new ObjectArrayList<>(new String[]{style}), 80, 80, false, false, true, false, false, TransportMode.TRAIN);
	}

	private static Rail loadOnlyRail(Path root) {
		final ObjectArraySet<Rail> loaded = new ObjectArraySet<>();
		new FileLoader<>(loaded, Rail::new, root, KEY, false);
		Assertions.assertEquals(1, loaded.size(), "Exactly one rail should be loaded");
		return loaded.iterator().next();
	}

	private static Path file(Path root, Rail rail) {
		final String hexId = rail.getHexId();
		final Path file = root.resolve(KEY).resolve(hexId.substring(hexId.length() - 2)).resolve(hexId);
		Assertions.assertTrue(Files.isRegularFile(file), "The rail should have been saved to " + file);
		return file;
	}

	/**
	 * Puts a directory that isn't empty where the file is, so writing, replacing or deleting the file fails.
	 */
	private static void blockFile(Path file) throws IOException {
		Files.delete(file);
		Files.createDirectory(file);
		Files.write(file.resolve("block"), new byte[]{1});
	}

	private static void unblockFile(Path file, @Nullable byte[] bytes) throws IOException {
		deleteDirectory(file);
		if (bytes != null) {
			Files.write(file, bytes);
		}
	}

	private static void deleteDirectory(Path root) throws IOException {
		try (final Stream<Path> stream = Files.walk(root)) {
			stream.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
		}
	}
}
