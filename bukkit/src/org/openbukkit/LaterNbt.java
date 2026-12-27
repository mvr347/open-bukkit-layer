// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

/** Binary NBT as a map that is parsed at its first use; guarded by the synchronized map around it. */
final class LaterNbt extends java.util.AbstractMap<String, Object> {
    private byte[] data;
    private java.util.Map<String, Object> parsed;

    LaterNbt(byte[] data) {
        this.data = data;
    }

    private java.util.Map<String, Object> parsed() {
        if (parsed == null) {
            try {
                parsed = BinaryNbt.readRoot(data);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("Unreadable entity data", e);
            }
            data = null;
        }
        return parsed;
    }

    @Override
    public Object get(Object key) {
        return parsed().get(key);
    }

    @Override
    public boolean containsKey(Object key) {
        return parsed().containsKey(key);
    }

    @Override
    public Object put(String key, Object value) {
        return parsed().put(key, value);
    }

    @Override
    public Object remove(Object key) {
        return parsed().remove(key);
    }

    @Override
    public java.util.Set<java.util.Map.Entry<String, Object>> entrySet() {
        return parsed().entrySet();
    }
}
