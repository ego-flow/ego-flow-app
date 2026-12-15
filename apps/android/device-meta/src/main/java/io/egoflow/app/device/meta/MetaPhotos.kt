/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * All rights reserved.
 *
 * This source code is licensed under the license found in the
 * LICENSE file in the root directory of this source tree.
 * Modified in this repository for EgoFlow; see THIRD_PARTY_NOTICES.md.
 */

// Photo decoding for glasses captures, moved here from the app's StreamViewModel.

package io.egoflow.app.device.meta

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.meta.wearable.dat.camera.types.PhotoData
import java.io.ByteArrayInputStream
import java.io.IOException

private const val TAG = "MetaPhotos"

internal fun decodePhoto(photo: PhotoData): Bitmap =
    when (photo) {
      is PhotoData.Bitmap -> photo.bitmap
      is PhotoData.HEIC -> {
        val byteArray = ByteArray(photo.data.remaining())
        photo.data.get(byteArray)

        val exifInfo = getExifInfo(byteArray)
        val transform = getTransform(exifInfo)
        decodeHeic(byteArray, transform)
      }
    }

private fun decodeHeic(heicBytes: ByteArray, transform: Matrix): Bitmap {
  val bitmap = BitmapFactory.decodeByteArray(heicBytes, 0, heicBytes.size)
  return applyTransform(bitmap, transform)
}

private fun getExifInfo(heicBytes: ByteArray): ExifInterface? {
  return try {
    ByteArrayInputStream(heicBytes).use { inputStream -> ExifInterface(inputStream) }
  } catch (e: IOException) {
    Log.w(TAG, "Failed to read EXIF from HEIC", e)
    null
  }
}

private fun getTransform(exifInfo: ExifInterface?): Matrix {
  val matrix = Matrix()

  if (exifInfo == null) {
    return matrix
  }

  when (
      exifInfo.getAttributeInt(
          ExifInterface.TAG_ORIENTATION,
          ExifInterface.ORIENTATION_NORMAL,
      )
  ) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
    ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
    ExifInterface.ORIENTATION_TRANSPOSE -> {
      matrix.postRotate(90f)
      matrix.postScale(-1f, 1f)
    }
    ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
    ExifInterface.ORIENTATION_TRANSVERSE -> {
      matrix.postRotate(270f)
      matrix.postScale(-1f, 1f)
    }
    ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
    ExifInterface.ORIENTATION_NORMAL,
    ExifInterface.ORIENTATION_UNDEFINED -> {}
  }

  return matrix
}

private fun applyTransform(bitmap: Bitmap, matrix: Matrix): Bitmap {
  if (matrix.isIdentity) {
    return bitmap
  }

  return try {
    val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (transformed != bitmap) {
      bitmap.recycle()
    }
    transformed
  } catch (e: OutOfMemoryError) {
    Log.e(TAG, "Failed to apply transformation due to memory", e)
    bitmap
  }
}
