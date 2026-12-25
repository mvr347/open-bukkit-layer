// SPDX-License-Identifier: GPL-3.0-only
package me.lucko.spark.api.placeholder;

/** spark's placeholders (as {@code tps} or {@code cpu_process_1m}); null for an unknown one. */
public interface PlaceholderResolver {
    /** The value as text with legacy colour codes. */
    String resolveLegacyFormatting(String placeholder);

    /** The value as a JSON text component. */
    String resolveComponentJson(String placeholder);
}
