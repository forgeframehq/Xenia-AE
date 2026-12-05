/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * Copyright 2020 Ben Vanik. All rights reserved.                             *
 * Released under the BSD license - see LICENSE in the root for more details. *
 ******************************************************************************
 */
#include "xe_saf_stfs_file.h"
#include "xe_saf_stfs_entry.h"
#include <algorithm>
#include <cerrno>
#include <limits>
#include <unistd.h>
namespace xe {
    namespace vfs {

        SAF_StfsFile::SAF_StfsFile(uint32_t file_access,
                                             SAF_StfsEntry* entry)
                : File(file_access, entry), entry_(entry) {}

        SAF_StfsFile::~SAF_StfsFile() = default;

        void SAF_StfsFile::Destroy() { delete this; }

        X_STATUS SAF_StfsFile::ReadSync(std::span<uint8_t> buffer,
                                             size_t byte_offset,
                                             size_t* out_bytes_read) {
            *out_bytes_read = 0;
            if (buffer.empty()) {
                return X_STATUS_SUCCESS;
            }
            if (byte_offset >= entry_->size()) {
                return X_STATUS_END_OF_FILE;
            }

            size_t skip = byte_offset;
            size_t remaining = std::min(buffer.size(), entry_->size() - byte_offset);
            for (const auto& record : entry_->block_list()) {
                if (skip >= record.length) {
                    skip -= record.length;
                    continue;
                }
                auto file = entry_->files()->find(record.file);
                if (file == entry_->files()->end()) {
                    return X_STATUS_UNSUCCESSFUL;
                }

                size_t offset = skip;
                size_t length = std::min(record.length - offset, remaining);
                skip = 0;
                while (length != 0) {
                    if (record.offset > std::numeric_limits<off_t>::max() ||
                        offset > static_cast<size_t>(std::numeric_limits<off_t>::max()) - record.offset) {
                        return X_STATUS_UNSUCCESSFUL;
                    }
                    // Shared package descriptors must not use a shared seek cursor.
                    ssize_t count = pread(file->second, buffer.data() + *out_bytes_read,
                                          length, static_cast<off_t>(record.offset + offset));
                    if (count < 0 && errno == EINTR) {
                        continue;
                    }
                    if (count <= 0) {
                        return X_STATUS_UNSUCCESSFUL;
                    }
                    const size_t n = static_cast<size_t>(count);
                    *out_bytes_read += n;
                    offset += n;
                    length -= n;
                    remaining -= n;
                }
                if (remaining == 0) {
                    return X_STATUS_SUCCESS;
                }
            }
            return X_STATUS_UNSUCCESSFUL;
        }

    }  // namespace vfs
}  // namespace xe