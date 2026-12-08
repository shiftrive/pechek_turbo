LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := pechek_direct_ethernet
LOCAL_CFLAGS := -std=c11 -Wall -Wextra -D_POSIX_C_SOURCE=200809L
LOCAL_LDFLAGS := -Wl,-z,max-page-size=16384
LOCAL_C_INCLUDES := $(LOCAL_PATH)/port $(LOCAL_PATH)/third_party/lwip/src/include
LOCAL_SRC_FILES := direct_tcp.c \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(LOCAL_PATH)/third_party/lwip/src/core/*.c)) \
    $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(LOCAL_PATH)/third_party/lwip/src/core/ipv4/*.c)) \
    third_party/lwip/src/netif/ethernet.c
include $(BUILD_SHARED_LIBRARY)
