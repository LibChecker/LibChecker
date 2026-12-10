package com.absinthe.libchecker.database.backup

/**
 *  MIT License
 *
 *  Copyright (c) 2022 Raphael Ebner
 *
 *  Permission is hereby granted, free of charge, to any person obtaining a copy
 *  of this software and associated documentation files (the "Software"), to deal
 *  in the Software without restriction, including without limitation the rights
 *  to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *  copies of the Software, and to permit persons to whom the Software is
 *  furnished to do so, subject to the following conditions:
 *
 *  The above copyright notice and this permission notice shall be included in all
 *  copies or substantial portions of the Software.
 *
 *  THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 *  IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 *  FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 *  AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 *  LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 *  OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 *  SOFTWARE.
 */
data class RoomBackupResult(
  val success: Boolean,
  val message: String,
  val exitCode: Int
) {
  companion object {
    const val EXIT_CODE_SUCCESS = 0
    const val EXIT_CODE_ERROR = 1
    const val EXIT_CODE_ERROR_BACKUP_FILE_CHOOSER = 2
    const val EXIT_CODE_ERROR_RESTORE_BACKUP_IS_ENCRYPTED = 9
    const val EXIT_CODE_REOPEN_ORIGINAL_DATABASE = 14
  }
}
