package org.postgresql.client.core;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a type as <b>Experimental</b> in the sense of ADR-0020: exported for early use and feedback,
 * and explicitly <em>not</em> covered by the compatibility contract. It may change incompatibly, or
 * be removed, in any release.
 *
 * <p>The tier is a deliberate choice recorded in {@code docs/api-surface.md}, not something inferred
 * from visibility -- this annotation only restates the manifest where a reader will actually see it,
 * in the javadoc and in an IDE. {@code ApiSurfaceManifestTest} keeps the two in agreement, so the
 * annotation cannot drift from the manifest.
 *
 * <p>Absence of this annotation does not mean Stable. A type is Stable only if the manifest says so;
 * anything not in the manifest at all is Internal and carries no guarantee whatsoever.
 *
 * <p>Retained at runtime so tooling (and the manifest test) can read it reflectively.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Experimental
public @interface Experimental {}
