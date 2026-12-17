# Publisher trial consumer

This standalone Maven build resolves the thin SUSHI and Jekyll artifacts through their published
POM structure. It is outside the reactor and is not a change to the publisher. From the repo root
run the following commands using the same Maven repository for both steps.

```sh
mvn -B -ntp -Drevision=0.0.1-review01 clean install
mvn -B -ntp -f integration/publisher-consumer/pom.xml -Dtools.version=0.0.1-review01 verify
```

To qualify a deployed candidate, run just the second command against the intended repository with
its real version and a fresh local Maven cache. CI uses the versioned install in its temporary cache.

[PublisherTrial](src/main/java/org/hl7/fhir/trial/PublisherTrial.java) demonstrates separate Java processes
on a plain Java classpath. Run with an existing scratch root outside the source and a disposable IG copy.
Pass the version read from fsh.ini or null, the build mode, and a positive timeout. AUTOBUILD and
PUBLICATION require the upstream check. Supply the publisher-owned YAML and chosen zone for Jekyll.
The child receives the parent file access policy, allowed paths and home directory.
This standalone test harness does not transfer custom in-memory network or package policies.
Use the separate publisher adapter to exercise its offline and cache settings.

Each invocation gets a fresh directory, build.log, and a pending output. Only a successful process
can return a complete directory. Keep the previous result until the next call succeeds. The host owns
retention and cleanup, including failed or timed-out workspaces. Never point the next stage at pending.
For SUSHI, merge the result into the trial IG before preparing publisher pages, including any generated
input/pagecontent. No existing IG output is replaced by this example.

For two independent completed IG builds, run
`python -B scripts/compare_publisher.py REFERENCE_IG CANDIDATE_IG` from the repository root.
Both roots need output; fsh-generated is compared when either root has it. The comparison normalizes
rendered HTML with domdiff, compares other files byte-for-byte, and identifies changed IG resource
indexes. The publisher's QA reports (`output/qa.json`, `qa.html`, `qa.min.html`, `qa.txt`) carry the
run's date and time: by default they must exist on both sides but their content is not compared, and
the report lists them as ignored. Add `<stage>/<path>` patterns with `--ignore PATTERN` (repeatable),
or compare everything with `--no-default-ignores`. Other timestamp differences are still reported for
review. Keep the original build logs for independent warning and exit-status comparisons.
