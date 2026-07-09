/*
 * H3: Gradle init script that swaps our compat driver in for the
 * org.postgresql:postgresql that Hibernate's `pgsql` profile resolves, without
 * editing a single file in the Hibernate checkout.
 *
 * See docs/plans/test-vs-hibernate.md. Unlike the pgjdbc harness there is no
 * compile-time exclusion here: Hibernate's tests are written against Hibernate's
 * own API, so this is a pure runtime driver swap. The whole job of this script is
 * the GAV-shadow substitution -- point org.postgresql:postgresql at the compat
 * jar we published to a local Maven repo -- plus an optional JDBC endpoint
 * override for the case where the database is not on the profile's default host.
 *
 * Inputs are passed as -D system properties:
 *   compat.repo               path to the local Maven repo holding our shadowed
 *                             org.postgresql:postgresql:<version> (from publish-shadow.py)
 *   compat.postgresqlVersion  the version we published the compat jar under
 *   compat.jdbcUrl   (opt)    JDBC URL to force onto the test tasks
 *   compat.jdbcUser  (opt)    JDBC user to force onto the test tasks
 *   compat.jdbcPass  (opt)    JDBC password to force onto the test tasks
 *
 * The GAV-shadow approach is preferred over a raw classpath swap because
 * Hibernate's dialect auto-detection keys off the driver artifact and its
 * reported version; presenting our driver under the real coordinates keeps that
 * path honest.
 */

import org.gradle.api.tasks.testing.Test

fun requiredProp(key: String): String =
    System.getProperty(key) ?: throw GradleException("harness.init: missing -D$key")

val compatRepo = File(requiredProp("compat.repo"))
val compatVersion = requiredProp("compat.postgresqlVersion")
val jdbcUrl: String? = System.getProperty("compat.jdbcUrl")
val jdbcUser: String? = System.getProperty("compat.jdbcUser")
val jdbcPass: String? = System.getProperty("compat.jdbcPass")

if (!compatRepo.isDirectory)
    throw GradleException("harness.init: compat local Maven repo not found: $compatRepo")

// Add our local Maven repo to the SETTINGS dependency resolution, alongside the
// build's own repositories (Hibernate declares mavenCentral there). It must go here
// and NOT at the project level: Hibernate leaves repositoriesMode at its default
// (PREFER_PROJECT), under which a single project-level repository makes Gradle
// ignore ALL settings repositories for that project -- which drops mavenCentral and
// breaks unrelated resolution (jaxb/xjc). Registering in settings keeps the build's
// repositories intact and simply makes our shadowed coordinate findable too.
gradle.settingsEvaluated { settings ->
    settings.dependencyResolutionManagement.repositories.maven { url = uri(compatRepo) }
}

gradle.allprojects {
    // Force every org.postgresql:postgresql request -- whatever version the build
    // asks for -- onto the compat jar we published. Substituting the same module
    // at a different version is exactly what dependencySubstitution is for. This is
    // a resolution rule, not a repository, so it does not trip PREFER_PROJECT.
    configurations.all {
        resolutionStrategy.dependencySubstitution {
            substitute(module("org.postgresql:postgresql"))
                .using(module("org.postgresql:postgresql:$compatVersion"))
        }
    }

    // Optional endpoint override. The reliable path is to provision the database to
    // match the profile's stock endpoint (see run.sh); when it cannot be, force the
    // connection coordinates onto the test tasks as system properties so the
    // profile's own url/user/pass are overridden at runtime.
    if (jdbcUrl != null) {
        tasks.withType(Test::class.java).configureEach {
            systemProperty("jdbc.url", jdbcUrl)
            if (jdbcUser != null) systemProperty("jdbc.user", jdbcUser)
            if (jdbcPass != null) systemProperty("jdbc.pass", jdbcPass)
        }
    }
}
