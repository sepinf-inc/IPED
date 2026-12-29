---
name: compare-with-master
description: Processes the same evidence with master and with a change of IPED, and compares items, errors, time and memory. Use before a PR that changes the processing (parsers, signatures, categories, carving, hashes) or its speed.
---

1. **Build both versions** with the skill `build-and-test`, each in its own folder. For master, use the commit where the branch started, or the newer changes of master show up as differences too:

   ```
   git worktree add --detach ../iped-master $(git merge-base HEAD <remote of sepinf-inc/IPED>/master)
   ```

2. **Choose the evidence.** It must have files that the change affects. The ZIP with the test files of the parsers (see `build-and-test`) is a good start. If it doesn't have such files, make some samples or ask the user which evidence to use.

3. **Process it with both versions**, with the same options and configuration, each into its own new output folder. Use the same file or folder of evidence, because a copy in another place has other dates and paths. If it is a folder, delete the `-shm` and `-wal` files that the first run leaves in it.

4. **Compare the items:**

   ```
   "$JAVA_HOME/bin/java" .agents/skills/compare-with-master/scripts/CompareItems.java <output of master>/FileList.csv <output of the change>/FileList.csv
   ```

   With that ZIP, two runs of the same version differ only in its access date and in the hashes of `test_software_Full_Report`. Every other difference needs an explanation. The lists don't have the text and metadata of the items: if the change affects those, compare the output of the parser in a unit test.

5. **Compare the logs** (`log/IPED-<date>.log` in each release): the statistics near the end, such as `Timeouts`, `Parsing Exceptions`, `I/O read errors`, `Total Carved Items` and `Total processed`, and the lines with `[ERROR]` or `[WARN]`.

6. **Compare time and memory** if the change is meant to improve them or could make them worse:
   - Run one version at a time, at least 3 times each, taking turns, with nothing else running.
   - The time is in the line `Total processed` of the log.
   - For the memory, add `-Xlog:gc:file=gc-%p.log` before `-jar` and compare the heap sizes after the collections. The larger of the two files is the one of the processing.
   - Differences smaller than those between runs of the same version mean nothing.

Report a short table with both versions and say for each difference whether the change explains it. Remove the worktree at the end (`git worktree remove ../iped-master`).
