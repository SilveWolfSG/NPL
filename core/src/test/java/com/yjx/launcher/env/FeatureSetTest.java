package com.yjx.launcher.env;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureSetTest {

    @Test
    void defaultsDisableCustomResolutionAndUnknownFlags() {
        FeatureSet features = FeatureSet.defaults();
        assertFalse(features.isEnabled("has_custom_resolution"));
        assertFalse(features.isEnabled("is_demo_user"));
        assertFalse(features.isEnabled("never_set"));
    }

    @Test
    void setReturnsSameInstanceAndCanTurnFlagsOffAgain() {
        FeatureSet features = FeatureSet.defaults();
        assertSame(features, features.set("has_custom_resolution", true));
        assertTrue(features.isEnabled("has_custom_resolution"));
        assertTrue(features.set("is_demo_user", true).isEnabled("is_demo_user"));
        assertFalse(features.set("is_demo_user", false).isEnabled("is_demo_user"));
    }

    @Test
    void asMapIsASnapshotAndImmutable() {
        FeatureSet features = FeatureSet.defaults().set("has_custom_resolution", true);
        Map<String, Boolean> snapshot = features.asMap();
        assertEquals(Boolean.TRUE, snapshot.get("has_custom_resolution"));
        features.set("has_custom_resolution", false);
        assertEquals(Boolean.TRUE, snapshot.get("has_custom_resolution"), "asMap 应是快照");
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("x", true));
    }
}
