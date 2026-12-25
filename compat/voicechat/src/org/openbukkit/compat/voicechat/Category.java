// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.VolumeCategory;

/** A volume category: a slider in the players' voice chat settings. */
record Category(
        String getId,
        String getName,
        String getNameTranslationKey,
        String getDescription,
        String getDescriptionTranslationKey,
        int[][] getIcon)
        implements VolumeCategory {

    /** The icon ({@code [x][y]}, 16 by 16) as ARGB pixels row by row; null without one. */
    int[] pixels() {
        if (getIcon == null || getIcon.length != 16) {
            return null;
        }
        int[] out = new int[256];
        for (int x = 0; x < 16; x++) {
            if (getIcon[x] == null || getIcon[x].length != 16) {
                return null;
            }
            for (int y = 0; y < 16; y++) {
                out[y * 16 + x] = getIcon[x][y];
            }
        }
        return out;
    }

    static final class Builder implements VolumeCategory.Builder {
        private String id, name, nameKey, description, descriptionKey;
        private int[][] icon;

        @Override
        public Builder setId(String id) {
            this.id = id;
            return this;
        }

        @Override
        public Builder setName(String name) {
            this.name = name;
            return this;
        }

        @Override
        public Builder setNameTranslationKey(String key) {
            this.nameKey = key;
            return this;
        }

        @Override
        public Builder setDescription(String description) {
            this.description = description;
            return this;
        }

        @Override
        public Builder setDescriptionTranslationKey(String key) {
            this.descriptionKey = key;
            return this;
        }

        @Override
        public Builder setIcon(int[][] icon) {
            this.icon = icon;
            return this;
        }

        @Override
        public VolumeCategory build() {
            if (id == null) {
                throw new IllegalStateException("id missing");
            }
            if (name == null) {
                throw new IllegalStateException("name missing");
            }
            return new Category(id, name, nameKey, description, descriptionKey, icon);
        }
    }
}
