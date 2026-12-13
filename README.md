# Transport Simulation Core

This project abstracts all station, route, depot, vehicle code, etc. to a separate project, allowing for better performance when used in a game. This is designed to be used with [Minecraft Transit Railway](https://github.com/jonafanho/Minecraft-Transit-Railway).

The code is very much work in progress, so don't report issues or fork the code yet!

## Benchmarks

`./gradlew generateJavaSchemaClasses benchmark` runs the headless engine benchmarks in `src/test/java/org/mtr/core/benchmark/EngineBenchmark.java`: world load, autosave, rail ticks with clients and depot path finding.
They are not part of `test`, and the numbers are information only: nothing passes or fails.
The table is printed and written to `build/benchmark/results.txt`. A run takes about 3 minutes and needs 4 GB of heap.
`benchmarks/baseline.txt` is a run from one machine. Numbers depend on the machine, so compare runs made on the same machine only.
