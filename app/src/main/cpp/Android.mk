# Native part of SkyWatch: librtlsdr (RTL-SDR Blog fork) and libusb, built from the sources in
# third_party and linked into one library for the plugin. Built with ndk-build, the same way as
# the ATAK SDK's hellojni sample. Licenses: see ../../../../licenses and ../../../../NOTICE.
LOCAL_PATH := $(call my-dir)

# ---- libusb 1.0.27, LGPL-2.1-or-later, unmodified --------------------------------------------
include $(CLEAR_VARS)
LOCAL_MODULE := usb1.0
LOCAL_SRC_FILES := \
  third_party/libusb/libusb/core.c \
  third_party/libusb/libusb/descriptor.c \
  third_party/libusb/libusb/hotplug.c \
  third_party/libusb/libusb/io.c \
  third_party/libusb/libusb/sync.c \
  third_party/libusb/libusb/strerror.c \
  third_party/libusb/libusb/os/linux_usbfs.c \
  third_party/libusb/libusb/os/events_posix.c \
  third_party/libusb/libusb/os/threads_posix.c \
  third_party/libusb/libusb/os/linux_netlink.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/third_party/libusb/android $(LOCAL_PATH)/third_party/libusb/libusb \
  $(LOCAL_PATH)/third_party/libusb/libusb/os
LOCAL_CFLAGS := -O2 -pthread -fvisibility=hidden -Wno-unused-parameter -Wno-sign-compare
include $(BUILD_STATIC_LIBRARY)

# ---- librtlsdr from rtl-sdr-blog, GPL-2.0-or-later, with the rtlsdr_open_fd change -------------
include $(CLEAR_VARS)
LOCAL_MODULE := rtlsdr
LOCAL_SRC_FILES := \
  third_party/rtl-sdr-blog/src/librtlsdr.c \
  third_party/rtl-sdr-blog/src/tuner_e4k.c \
  third_party/rtl-sdr-blog/src/tuner_fc0012.c \
  third_party/rtl-sdr-blog/src/tuner_fc0013.c \
  third_party/rtl-sdr-blog/src/tuner_fc2580.c \
  third_party/rtl-sdr-blog/src/tuner_r82xx.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/third_party/rtl-sdr-blog/include $(LOCAL_PATH)/third_party/libusb/libusb
LOCAL_CFLAGS := -O2 -DRTLSDR_STATIC -Wno-unused-parameter -Wno-sign-compare -Wno-unused-variable
LOCAL_STATIC_LIBRARIES := usb1.0
include $(BUILD_STATIC_LIBRARY)

# ---- SkyWatch JNI bridge -----------------------------------------------------------------------
include $(CLEAR_VARS)
LOCAL_MODULE := skywatch_rtl
LOCAL_SRC_FILES := skywatch_rtl.c
LOCAL_C_INCLUDES := $(LOCAL_PATH)/third_party/rtl-sdr-blog/include $(LOCAL_PATH)/third_party/libusb/libusb
LOCAL_CFLAGS := -O2 -DRTLSDR_STATIC
LOCAL_STATIC_LIBRARIES := rtlsdr usb1.0
LOCAL_LDLIBS := -llog -lm
# keep the library loadable on devices with 16 KB memory pages (Android 15 and later)
LOCAL_LDFLAGS += -Wl,-z,max-page-size=16384
include $(BUILD_SHARED_LIBRARY)
