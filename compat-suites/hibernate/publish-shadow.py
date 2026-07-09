#!/usr/bin/env python3
#
# H2: the GAV-shadow publisher.
#
# Publish our compat driver into a local Maven repository under PostgreSQL's own
# coordinates, org.postgresql:postgresql:<version>, so a downstream build (here
# Hibernate; later jOOQ and Spring) that asks for org.postgresql:postgresql
# resolves *our* jar instead. The harness init script forces the version and adds
# this repo (see harness.init.gradle.kts).
#
# We reuse the same compat uber-jar the pgjdbc suite tests -- it already owns the
# whole org.postgresql.* namespace in one artifact. The only runtime dependency
# the uber-jar does not shade is slf4j-api (scoped provided), so the generated POM
# declares it; without slf4j-api on the classpath the driver's logger init fails
# and every connection reads as a compat regression.
#
# This lays out a Maven repo directory by hand rather than shelling out to
# `mvn install:install-file`, so it has no Maven dependency of its own and is
# trivially reusable by the jOOQ and Spring harnesses.
#
# Usage:
#   publish-shadow.py --uber-jar PATH --version VER --repo DIR [--slf4j-version VER]
#
# Prints the published coordinate to stdout.

import argparse
import os
import shutil
import sys

GROUP = "org.postgresql"
ARTIFACT = "postgresql"

POM_TEMPLATE = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>
  <groupId>{group}</groupId>
  <artifactId>{artifact}</artifactId>
  <version>{version}</version>
  <packaging>jar</packaging>
  <name>pg-java compat (GAV shadow of {group}:{artifact})</name>
  <description>
    The pg-java pgjdbc-compat uber-jar published under PostgreSQL's own
    coordinates so a compat suite resolves it in place of the real pgjdbc driver.
    Not a real PostgreSQL JDBC driver release; a test-harness substitution only.
  </description>
  <dependencies>
{slf4j_dep}  </dependencies>
</project>
"""

SLF4J_DEP = """    <dependency>
      <groupId>org.slf4j</groupId>
      <artifactId>slf4j-api</artifactId>
      <version>{version}</version>
      <scope>runtime</scope>
    </dependency>
"""


def main(argv):
    ap = argparse.ArgumentParser(description="Publish the compat uber-jar as a GAV shadow of org.postgresql:postgresql.")
    ap.add_argument("--uber-jar", required=True, help="compat uber-jar to publish")
    ap.add_argument("--version", required=True, help="version to publish the shadow under")
    ap.add_argument("--repo", required=True, help="local Maven repo directory to write into")
    ap.add_argument("--slf4j-version", default="2.0.17",
                    help="slf4j-api version to declare in the POM (pass empty to skip the dep)")
    args = ap.parse_args(argv)

    if not os.path.isfile(args.uber_jar):
        print(f"error: uber-jar not found: {args.uber_jar}", file=sys.stderr)
        return 2

    dest_dir = os.path.join(args.repo, *GROUP.split("."), ARTIFACT, args.version)
    os.makedirs(dest_dir, exist_ok=True)

    jar_path = os.path.join(dest_dir, f"{ARTIFACT}-{args.version}.jar")
    pom_path = os.path.join(dest_dir, f"{ARTIFACT}-{args.version}.pom")

    shutil.copyfile(args.uber_jar, jar_path)

    slf4j_dep = SLF4J_DEP.format(version=args.slf4j_version) if args.slf4j_version else ""
    with open(pom_path, "w") as f:
        f.write(POM_TEMPLATE.format(group=GROUP, artifact=ARTIFACT, version=args.version, slf4j_dep=slf4j_dep))

    coord = f"{GROUP}:{ARTIFACT}:{args.version}"
    print(f"published {coord}", file=sys.stderr)
    print(f"  jar -> {jar_path}", file=sys.stderr)
    print(f"  pom -> {pom_path}", file=sys.stderr)
    if not args.slf4j_version:
        print("  note: no slf4j-api dep declared (pass --slf4j-version to add it)", file=sys.stderr)
    print(coord)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
