/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2020 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */

#include <string>

#include <sys/system_properties.h>

#include "xenia/base/system.h"

namespace xe {
    void ShowSimpleMessageBox(SimpleMessageBoxType type, std::string_view message) {
    }

    void LaunchFileExplorer(const std::filesystem::path& path) {}

    void LaunchWebBrowser(const std::string_view url) {}

    bool SetProcessPriorityClass(const uint32_t priority_class) { return true; }

    bool IsUseNexusForGameBarEnabled() { return false; }

    // Used by the core's crash report.
    std::string GetPlatformDescription() {
        char release[PROP_VALUE_MAX] = {0};
        char model[PROP_VALUE_MAX] = {0};
        __system_property_get("ro.build.version.release", release);
        __system_property_get("ro.product.model", model);
        std::string description = "Android";
        if (release[0]) {
            description += " ";
            description += release;
        }
        if (model[0]) {
            description += ", ";
            description += model;
        }
        return description + ", arm64";
    }
}