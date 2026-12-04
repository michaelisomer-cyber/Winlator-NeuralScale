/*
 * DroidDeck synthetic libudev gamepad enumerator for Wine/Proton winebus.so & SDL2.
 * Ported from DroidDeck (tools/linuxfs/preload/inputudev.c) and adapted for Android Bionic NDK.
 *
 * Exposes FAKE_EVDEV_MEMFD_PATHS slots (/dev/input/event0..3) through libudev enumeration
 * and /sys/class/input/ realpath with ID_INPUT=1 and ID_INPUT_JOYSTICK=1, without overriding
 * global dlsym on Bionic (preserving zero-conflict operation with Hexagon HTP NPU dlopen/dlsym).
 */

#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <limits.h>
#include <linux/input.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/sysmacros.h>
#include <sys/types.h>
#include <unistd.h>

#define RING_MAX 4
#define UINPUT_BASE 16
#define PAD_MAX 64
#define EVENT_MINOR_BASE 64

#define PAD_GENERIC_UEVENT_FORMAT \
  "PRODUCT=6/28de/11ff/110\n"     \
  "NAME=\"Generic HID Gamepad %d\"\n" \
  "PHYS=\"usb-fakeinput/input%d\"\n"

#define PAD_XBOX360_UEVENT_FORMAT \
  "PRODUCT=3/45e/28e/110\n"       \
  "NAME=\"Xbox 360 Controller (%d)\"\n" \
  "PHYS=\"usb-fakeinput/input%d\"\n"

#define PARENT_NAME "droiddeck-input"
#define PARENT_SYSPATH_FORMAT "/sys/devices/droiddeck%d/" PARENT_NAME "%d"
#define EVENT_SYSPATH_FORMAT PARENT_SYSPATH_FORMAT "/event%d"

struct pad {
  char syspath[80];
  char devnode[32];
  char sysname[24];
  char uevent[256];
  dev_t devnum;
  int node;
  int parent;
  int live;
};

static const char *ring_uevent_format(void);

static struct pad pads[PAD_MAX];
static struct pad parents[PAD_MAX];
static int pad_count;
static pthread_mutex_t virtual_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t enumerate_lock = PTHREAD_MUTEX_INITIALIZER;

static void make_parent(int node, const struct pad *pad, struct pad *parent) {
  snprintf(parent->syspath, sizeof(parent->syspath), PARENT_SYSPATH_FORMAT, node, node);
  snprintf(parent->sysname, sizeof(parent->sysname), PARENT_NAME "%d", node);
  parent->devnode[0] = '\0';
  memcpy(parent->uevent, pad->uevent, sizeof(parent->uevent));
  parent->devnum = makedev(0, 0);
  parent->node = node;
  parent->parent = 1;
  parent->live = pad->live;
}

static void sync_parent(int node) {
  make_parent(node, &pads[node], &parents[node]);
}

static const char *ring_uevent_format(void) {
  const char *identity = getenv("FAKE_EVDEV_IDENTITY");
  if (identity != NULL && strcmp(identity, "xbox360") == 0) {
    return PAD_XBOX360_UEVENT_FORMAT;
  }
  return PAD_GENERIC_UEVENT_FORMAT;
}

static void discover_pads(void) {
  const char *spec = getenv("FAKE_EVDEV_MEMFD_PATHS");
  const char *entry;

  if (spec == NULL) return;
  for (entry = spec; *entry != '\0';) {
    char *end;
    long slot = strtol(entry, &end, 10);

    if (end != entry && *end == '=' && slot >= 0 && slot < RING_MAX) {
      struct pad *pad = &pads[slot];

      if (pad->devnode[0] == '\0') {
        snprintf(pad->sysname, sizeof(pad->sysname), "event%ld", slot);
        snprintf(pad->syspath, sizeof(pad->syspath), EVENT_SYSPATH_FORMAT, (int)slot, (int)slot,
                 (int)slot);
        snprintf(pad->devnode, sizeof(pad->devnode), "/dev/input/event%ld", slot);
        snprintf(pad->uevent, sizeof(pad->uevent), ring_uevent_format(), (int)slot, (int)slot);
        pad->devnum = makedev(13, EVENT_MINOR_BASE + (unsigned int)slot);
        pad->node = (int)slot;
        pad->live = 1;
        if (slot >= pad_count) pad_count = (int)slot + 1;
        sync_parent((int)slot);
      }
    }
    entry = strchr(entry, ';');
    if (entry == NULL) break;
    entry++;
  }
}

static void ensure_pads(void) {
  static pthread_once_t once = PTHREAD_ONCE_INIT;
  pthread_once(&once, discover_pads);
}

static int read_virtual_uevent(int node, char *buf, size_t size) {
  const char *dir = getenv("FAKE_EVDEV_DIR");
  char path[PATH_MAX];
  FILE *file;
  size_t length;

  if (dir == NULL) return 0;
  snprintf(path, sizeof(path), "%s/.uinput-event%d.uevent", dir, node);
  if ((file = fopen(path, "re")) == NULL) return 0;
  length = fread(buf, 1, size - 1, file);
  fclose(file);
  buf[length] = '\0';
  return length > 0;
}

static void refresh_locked(int node) {
  struct pad *pad = &pads[node];

  if (node >= UINPUT_BASE) {
    char uevent[sizeof(pad->uevent)];

    if (read_virtual_uevent(node, uevent, sizeof(uevent))) {
      snprintf(pad->sysname, sizeof(pad->sysname), "event%d", node);
      snprintf(pad->syspath, sizeof(pad->syspath), EVENT_SYSPATH_FORMAT, node, node, node);
      memcpy(pad->uevent, uevent, sizeof(uevent));
      pad->devnum = makedev(13, EVENT_MINOR_BASE + (unsigned int)node);
      snprintf(pad->devnode, sizeof(pad->devnode), "/dev/input/event%d", node);
      pad->node = node;
      pad->live = 1;
      if (node >= pad_count) pad_count = node + 1;
    } else {
      pad->devnode[0] = '\0';
      pad->live = 0;
    }
  } else if (pad->sysname[0] != '\0') {
    char path[PATH_MAX];
    const char *dir = getenv("FAKE_EVDEV_DIR");

    if (dir == NULL || snprintf(path, sizeof(path), "%s/event%d", dir, node) >= (int)sizeof(path) ||
        access(path, F_OK) != 0) {
      pad->devnode[0] = '\0';
      pad->live = 0;
    } else {
      snprintf(pad->devnode, sizeof(pad->devnode), "/dev/input/event%d", node);
      pad->live = 1;
      snprintf(pad->uevent, sizeof(pad->uevent), ring_uevent_format(), node, node);
    }
  }
  sync_parent(node);
}

static int snapshot_pad(int node, int parent, struct pad *out) {
  int found;

  if (node < 0 || node >= PAD_MAX) return 0;
  ensure_pads();
  pthread_mutex_lock(&virtual_lock);
  refresh_locked(node);
  found = parent ? parents[node].live : pads[node].devnode[0] != '\0';
  if (found) *out = parent ? parents[node] : pads[node];
  pthread_mutex_unlock(&virtual_lock);
  return found;
}

static int parse_number(const char **cursor) {
  int value = 0;

  if (**cursor < '0' || **cursor > '9') return -1;
  while (**cursor >= '0' && **cursor <= '9') {
    if (value < PAD_MAX) value = value * 10 + (*(*cursor) - '0');
    (*cursor)++;
  }
  return value;
}

static int match_numbered(const char **cursor, const char *literal, int node) {
  char expected[32];
  int length = snprintf(expected, sizeof(expected), "%s%d", literal, node);

  if (strncmp(*cursor, expected, (size_t)length) != 0) return 0;
  *cursor += length;
  return 1;
}

static int node_from_syspath(const char *syspath, int *child) {
  static const char virtual_prefix[] = "/sys/devices/virtual/input/droiddeck";
  static const char child_prefix[] = "/sys/devices/droiddeck";
  const char *cursor;
  int node;

  if (syspath == NULL) return -1;
  if (strncmp(syspath, virtual_prefix, sizeof(virtual_prefix) - 1) == 0) {
    cursor = syspath + sizeof(virtual_prefix) - 1;
    *child = 0;
  } else if (strncmp(syspath, child_prefix, sizeof(child_prefix) - 1) == 0) {
    cursor = syspath + sizeof(child_prefix) - 1;
    *child = 1;
  } else {
    return -1;
  }
  node = parse_number(&cursor);
  if (node < 0 || node >= PAD_MAX) return -1;
  if (!*child) {
    if (*cursor == '\0') return node;
    return match_numbered(&cursor, "/event", node) && *cursor == '\0' ? node : -1;
  }
  if (!match_numbered(&cursor, "/" PARENT_NAME, node)) return -1;
  if (*cursor == '\0') return node;
  if (!match_numbered(&cursor, "/event", node) || *cursor != '\0') return -1;
  *child = 0;
  return node;
}

static int syspath_pad(const char *syspath, struct pad *out) {
  int child = 0;
  int node = node_from_syspath(syspath, &child);

  return node >= 0 && snapshot_pad(node, child, out);
}

static int sysname_pad(const char *sysname, struct pad *out) {
  static const char parent_name[] = PARENT_NAME;
  const char *cursor;
  int parent;
  int node;

  if (strncmp(sysname, "event", 5) == 0) {
    cursor = sysname + 5;
    parent = 0;
  } else if (strncmp(sysname, parent_name, sizeof(parent_name) - 1) == 0) {
    cursor = sysname + sizeof(parent_name) - 1;
    parent = 1;
  } else {
    return 0;
  }
  node = parse_number(&cursor);
  return node >= 0 && *cursor == '\0' && snapshot_pad(node, parent, out);
}

#define HANDLE_MAX 256

static const char *const property_keys[] = {"DEVNAME", "DEVPATH", "ID_INPUT", "ID_INPUT_JOYSTICK"};

#define PROPERTY_COUNT (sizeof(property_keys) / sizeof(property_keys[0]))

struct handle {
  struct pad info;
  void *udev;
  struct handle *parent;
  int refs;
  char properties[PROPERTY_COUNT];
};

static struct handle handles[HANDLE_MAX];
static pthread_mutex_t handle_lock = PTHREAD_MUTEX_INITIALIZER;

static struct handle *live_handle(void *device) {
  uintptr_t offset = (uintptr_t)device - (uintptr_t)handles;
  struct handle *handle;

  if (offset >= sizeof(handles) || offset % sizeof(handles[0]) != 0) return NULL;
  handle = &handles[offset / sizeof(handles[0])];
  return handle->refs > 0 ? handle : NULL;
}

static struct handle *claim_slot(const struct pad *info, void *udev) {
  int i;

  for (i = 0; i < HANDLE_MAX; i++) {
    if (handles[i].refs == 0) {
      handles[i].refs = 1;
      handles[i].info = *info;
      handles[i].udev = udev;
      handles[i].parent = NULL;
      return &handles[i];
    }
  }
  return NULL;
}

static void *claim_handle(const struct pad *info, void *udev) {
  struct handle *handle;

  pthread_mutex_lock(&handle_lock);
  handle = claim_slot(info, udev);
  pthread_mutex_unlock(&handle_lock);
  return handle;
}

static int retain_handle(void *device) {
  struct handle *handle;

  pthread_mutex_lock(&handle_lock);
  handle = live_handle(device);
  if (handle != NULL) handle->refs++;
  pthread_mutex_unlock(&handle_lock);
  return handle != NULL;
}

static int release_handle(void *device) {
  struct handle *handle;
  int found;

  pthread_mutex_lock(&handle_lock);
  handle = live_handle(device);
  found = handle != NULL;
  while (handle != NULL && --handle->refs == 0) {
    struct handle *parent = handle->parent;

    handle->parent = NULL;
    handle = parent;
  }
  pthread_mutex_unlock(&handle_lock);
  return found;
}

static struct handle *device_handle(void *device) {
  struct handle *handle;

  if (device == NULL) return NULL;
  pthread_mutex_lock(&handle_lock);
  handle = live_handle(device);
  pthread_mutex_unlock(&handle_lock);
  return handle;
}

static struct pad *device_pad(void *device) {
  struct handle *handle = device_handle(device);

  return handle != NULL ? &handle->info : NULL;
}

static void *parent_device(void *device, struct pad *pad) {
  struct handle *handle;
  struct handle *parent = NULL;
  struct pad info;

  if (pad->parent) return NULL;
  make_parent(pad->node, pad, &info);
  pthread_mutex_lock(&handle_lock);
  handle = live_handle(device);
  if (handle != NULL) {
    if (handle->parent == NULL) handle->parent = claim_slot(&info, handle->udev);
    parent = handle->parent;
  }
  pthread_mutex_unlock(&handle_lock);
  return parent;
}

static const char *pad_property(const struct pad *pad, const char *key) {
  if (key == NULL) return NULL;
  if (strcmp(key, "ID_INPUT") == 0 || strcmp(key, "ID_INPUT_JOYSTICK") == 0) return "1";
  if (strcmp(key, "DEVNAME") == 0) return !pad->parent && pad->devnode[0] != '\0' ? pad->devnode : NULL;
  if (strcmp(key, "DEVPATH") == 0) return pad->syspath + 4;
  return NULL;
}

static struct handle *property_handle(void *entry, size_t *index) {
  uintptr_t offset = (uintptr_t)entry - (uintptr_t)handles;
  size_t within;

  if (offset >= sizeof(handles)) return NULL;
  within = offset % sizeof(handles[0]);
  if (within < offsetof(struct handle, properties) ||
      within >= offsetof(struct handle, properties) + PROPERTY_COUNT)
    return NULL;
  *index = within - offsetof(struct handle, properties);
  return &handles[offset / sizeof(handles[0])];
}

static void *next_property(struct handle *handle, size_t from) {
  size_t i;

  for (i = from; i < PROPERTY_COUNT; i++)
    if (pad_property(&handle->info, property_keys[i]) != NULL) return &handle->properties[i];
  return NULL;
}

static int syslink_pad(const char *path, struct pad *out) {
  static const char prefix[] = "/sys/class/input/";

  if (path == NULL || strncmp(path, prefix, sizeof(prefix) - 1) != 0) return 0;
  return sysname_pad(path + sizeof(prefix) - 1, out);
}

static void *next_symbol(const char *name) {
  return dlsym(RTLD_NEXT, name);
}

char *realpath(const char *path, char *resolved) {
  static char *(*real_realpath)(const char *, char *);
  struct pad pad;

  if (syslink_pad(path, &pad)) {
    if (resolved == NULL) return strdup(pad.syspath);
    memcpy(resolved, pad.syspath, strlen(pad.syspath) + 1);
    return resolved;
  }
  if (real_realpath == NULL) real_realpath = next_symbol("realpath");
  if (real_realpath == NULL) return NULL;
  return real_realpath(path, resolved);
}

void *udev_device_new_from_syspath(void *udev, const char *syspath) {
  static void *(*real_new)(void *, const char *);
  struct pad pad;

  if (syspath_pad(syspath, &pad)) return claim_handle(&pad, udev);
  if (real_new == NULL) real_new = next_symbol("udev_device_new_from_syspath");
  if (real_new == NULL) return NULL;
  return real_new(udev, syspath);
}

void *udev_device_ref(void *device) {
  static void *(*real_ref)(void *);

  if (retain_handle(device)) return device;
  if (real_ref == NULL) real_ref = next_symbol("udev_device_ref");
  if (real_ref == NULL) return NULL;
  return real_ref(device);
}

void *udev_device_unref(void *device) {
  static void *(*real_unref)(void *);

  if (release_handle(device)) return NULL;
  if (real_unref == NULL) real_unref = next_symbol("udev_device_unref");
  if (real_unref == NULL) return NULL;
  return real_unref(device);
}

const char *udev_device_get_devnode(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->parent || pad->devnode[0] == '\0' ? NULL : pad->devnode;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_devnode");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_syspath(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->syspath;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_syspath");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_devpath(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->syspath + 4;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_devpath");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_sysname(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->sysname;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_sysname");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_sysnum(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->sysname + strcspn(pad->sysname, "0123456789");
  if (real_get == NULL) real_get = next_symbol("udev_device_get_sysnum");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_subsystem(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return "input";
  if (real_get == NULL) real_get = next_symbol("udev_device_get_subsystem");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_devtype(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_devtype");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_action(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_action");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

const char *udev_device_get_driver(void *device) {
  static const char *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_driver");
  if (real_get == NULL) return NULL;
  return real_get(device);
}

dev_t udev_device_get_devnum(void *device) {
  static dev_t (*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad->devnum;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_devnum");
  if (real_get == NULL) return makedev(0, 0);
  return real_get(device);
}

void *udev_device_get_udev(void *device) {
  static void *(*real_get)(void *);
  struct handle *handle = device_handle(device);

  if (handle != NULL) return handle->udev;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_udev");
  return real_get != NULL ? real_get(device) : NULL;
}

int udev_device_get_is_initialized(void *device) {
  static int (*real_get)(void *);

  if (device_pad(device) != NULL) return 1;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_is_initialized");
  return real_get != NULL ? real_get(device) : 0;
}

void *udev_device_get_parent_with_subsystem_devtype(void *device, const char *subsystem,
                                                    const char *devtype) {
  static void *(*real_get)(void *, const char *, const char *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) {
    if (subsystem != NULL && strcmp(subsystem, "input") == 0 && devtype == NULL)
      return parent_device(device, pad);
    return NULL;
  }
  if (real_get == NULL) real_get = next_symbol("udev_device_get_parent_with_subsystem_devtype");
  if (real_get == NULL) return NULL;
  return real_get(device, subsystem, devtype);
}

const char *udev_device_get_sysattr_value(void *device, const char *attr) {
  static const char *(*real_get)(void *, const char *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return attr != NULL && strcmp(attr, "uevent") == 0 ? pad->uevent : NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_sysattr_value");
  if (real_get == NULL) return NULL;
  return real_get(device, attr);
}

const char *udev_device_get_property_value(void *device, const char *key) {
  static const char *(*real_get)(void *, const char *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return pad_property(pad, key);
  if (real_get == NULL) real_get = next_symbol("udev_device_get_property_value");
  if (real_get == NULL) return NULL;
  return real_get(device, key);
}

void *udev_device_get_parent(void *device) {
  static void *(*real_get)(void *);
  struct pad *pad = device_pad(device);

  if (pad != NULL) return parent_device(device, pad);
  if (real_get == NULL) real_get = next_symbol("udev_device_get_parent");
  return real_get != NULL ? real_get(device) : NULL;
}

int udev_device_has_tag(void *device, const char *tag) {
  static int (*real_has)(void *, const char *);

  if (device_pad(device) != NULL) return 0;
  if (real_has == NULL) real_has = next_symbol("udev_device_has_tag");
  return real_has != NULL ? real_has(device, tag) : 0;
}

void *udev_device_get_properties_list_entry(void *device) {
  static void *(*real_get)(void *);
  struct handle *handle = device_handle(device);

  if (handle != NULL) return next_property(handle, 0);
  if (real_get == NULL) real_get = next_symbol("udev_device_get_properties_list_entry");
  return real_get != NULL ? real_get(device) : NULL;
}

void *udev_device_get_tags_list_entry(void *device) {
  static void *(*real_get)(void *);

  if (device_pad(device) != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_tags_list_entry");
  return real_get != NULL ? real_get(device) : NULL;
}

void *udev_device_get_sysattr_list_entry(void *device) {
  static void *(*real_get)(void *);

  if (device_pad(device) != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_sysattr_list_entry");
  return real_get != NULL ? real_get(device) : NULL;
}

void *udev_device_get_current_tags_list_entry(void *device) {
  static void *(*real_get)(void *);

  if (device_pad(device) != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_current_tags_list_entry");
  return real_get != NULL ? real_get(device) : NULL;
}

int udev_device_has_current_tag(void *device, const char *tag) {
  static int (*real_has)(void *, const char *);

  if (device_pad(device) != NULL) return 0;
  if (real_has == NULL) real_has = next_symbol("udev_device_has_current_tag");
  return real_has != NULL ? real_has(device, tag) : 0;
}

void *udev_device_get_devlinks_list_entry(void *device) {
  static void *(*real_get)(void *);

  if (device_pad(device) != NULL) return NULL;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_devlinks_list_entry");
  return real_get != NULL ? real_get(device) : NULL;
}

unsigned long long udev_device_get_seqnum(void *device) {
  static unsigned long long (*real_get)(void *);

  if (device_pad(device) != NULL) return 0;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_seqnum");
  return real_get != NULL ? real_get(device) : 0;
}

unsigned long long udev_device_get_usec_since_initialized(void *device) {
  static unsigned long long (*real_get)(void *);

  if (device_pad(device) != NULL) return 0;
  if (real_get == NULL) real_get = next_symbol("udev_device_get_usec_since_initialized");
  return real_get != NULL ? real_get(device) : 0;
}

int udev_device_set_sysattr_value(void *device, const char *sysattr, const char *value) {
  static int (*real_set)(void *, const char *, const char *);

  if (device_pad(device) != NULL) return -EACCES;
  if (real_set == NULL) real_set = next_symbol("udev_device_set_sysattr_value");
  return real_set != NULL ? real_set(device, sysattr, value) : -ENOSYS;
}

void *udev_device_new_from_devnum(void *udev, char type, dev_t devnum) {
  static void *(*real_new)(void *, char, dev_t);
  struct pad pad;
  int node;

  for (node = 0; node < PAD_MAX; node++)
    if (snapshot_pad(node, 0, &pad) && pad.devnum == devnum) return claim_handle(&pad, udev);
  if (real_new == NULL) real_new = next_symbol("udev_device_new_from_devnum");
  return real_new != NULL ? real_new(udev, type, devnum) : NULL;
}

void *udev_device_new_from_subsystem_sysname(void *udev, const char *subsystem, const char *sysname) {
  static void *(*real_new)(void *, const char *, const char *);
  struct pad pad;

  if (subsystem != NULL && sysname != NULL && strcmp(subsystem, "input") == 0 && sysname_pad(sysname, &pad))
    return claim_handle(&pad, udev);
  if (real_new == NULL) real_new = next_symbol("udev_device_new_from_subsystem_sysname");
  return real_new != NULL ? real_new(udev, subsystem, sysname) : NULL;
}

#define ENTRY_MAX (PAD_MAX * 2)

struct enumerate {
  struct enumerate *next;
  void *real;
  void *real_head;
  int matched;
  int filtered;
  int parent_node;
  int real_parent;
  int real_listed;
  int scanned;
  int refs;
  char names[ENTRY_MAX][sizeof(pads[0].syspath)];
};

static struct enumerate *enumerates;

static struct enumerate *entry_state(void *entry, int *slot) {
  struct enumerate *state;

  pthread_mutex_lock(&enumerate_lock);
  for (state = enumerates; state != NULL; state = state->next) {
    uintptr_t offset = (uintptr_t)entry - (uintptr_t)state->names;

    if (offset < sizeof(state->names) && offset % sizeof(state->names[0]) == 0) {
      *slot = (int)(offset / sizeof(state->names[0]));
      break;
    }
  }
  pthread_mutex_unlock(&enumerate_lock);
  return state;
}

static struct enumerate *enumerate_state(void *enumerate) {
  struct enumerate *state;

  pthread_mutex_lock(&enumerate_lock);
  for (state = enumerates; state != NULL && state->real != enumerate; state = state->next) {
  }
  pthread_mutex_unlock(&enumerate_lock);
  return state;
}

void *udev_enumerate_new(void *udev) {
  static void *(*real_new)(void *);
  void *enumerate;
  struct enumerate *state;

  if (real_new == NULL) real_new = next_symbol("udev_enumerate_new");
  if (real_new == NULL) return NULL;
  enumerate = real_new(udev);
  if (enumerate == NULL) return NULL;
  state = calloc(1, sizeof(*state));
  if (state == NULL) return enumerate;
  state->real = enumerate;
  state->parent_node = -1;
  state->refs = 1;
  pthread_mutex_lock(&enumerate_lock);
  state->next = enumerates;
  enumerates = state;
  pthread_mutex_unlock(&enumerate_lock);
  return enumerate;
}

void *udev_enumerate_ref(void *enumerate) {
  static void *(*real_ref)(void *);
  struct enumerate *state = enumerate_state(enumerate);

  if (state != NULL) {
    pthread_mutex_lock(&enumerate_lock);
    state->refs++;
    pthread_mutex_unlock(&enumerate_lock);
  }
  if (real_ref == NULL) real_ref = next_symbol("udev_enumerate_ref");
  return real_ref != NULL ? real_ref(enumerate) : enumerate;
}

void *udev_enumerate_unref(void *enumerate) {
  static void *(*real_unref)(void *);
  struct enumerate *state = enumerate_state(enumerate);

  if (state != NULL) {
    pthread_mutex_lock(&enumerate_lock);
    if (--state->refs <= 0) {
      struct enumerate **link;

      for (link = &enumerates; *link != NULL && *link != state; link = &(*link)->next) {
      }
      if (*link != NULL) *link = state->next;
    } else {
      state = NULL;
    }
    pthread_mutex_unlock(&enumerate_lock);
    free(state);
  }
  if (real_unref == NULL) real_unref = next_symbol("udev_enumerate_unref");
  return real_unref != NULL ? real_unref(enumerate) : NULL;
}

int udev_enumerate_add_match_subsystem(void *enumerate, const char *subsystem) {
  static int (*real_add)(void *, const char *);
  struct enumerate *state = enumerate_state(enumerate);
  int rc;

  if (real_add == NULL) real_add = next_symbol("udev_enumerate_add_match_subsystem");
  rc = real_add != NULL ? real_add(enumerate, subsystem) : 0;
  if (rc == 0 && state != NULL && subsystem != NULL) {
    pthread_mutex_lock(&enumerate_lock);
    state->filtered = 1;
    state->matched = state->matched || strcmp(subsystem, "input") == 0;
    pthread_mutex_unlock(&enumerate_lock);
  }
  return rc;
}

int udev_enumerate_add_match_parent(void *enumerate, void *parent) {
  static int (*real_add)(void *, void *);
  struct enumerate *state = enumerate_state(enumerate);
  struct pad *pad = device_pad(parent);
  int rc;

  if (pad != NULL) {
    if (state == NULL) return -EINVAL;
    pthread_mutex_lock(&enumerate_lock);
    state->parent_node = pad->node;
    state->real_parent = 0;
    pthread_mutex_unlock(&enumerate_lock);
    return 0;
  }
  if (real_add == NULL) real_add = next_symbol("udev_enumerate_add_match_parent");
  rc = real_add != NULL ? real_add(enumerate, parent) : -ENOSYS;
  if (rc == 0 && state != NULL) {
    pthread_mutex_lock(&enumerate_lock);
    state->parent_node = -1;
    state->real_parent = 1;
    pthread_mutex_unlock(&enumerate_lock);
  }
  return rc;
}

static void *real_get_list_entry(void *enumerate) {
  static void *(*real_get)(void *);

  if (real_get == NULL) real_get = next_symbol("udev_enumerate_get_list_entry");
  return real_get != NULL ? real_get(enumerate) : NULL;
}

int udev_enumerate_scan_devices(void *enumerate) {
  static int (*real_scan)(void *);
  struct enumerate *state = enumerate_state(enumerate);
  char names[ENTRY_MAX][sizeof(pads[0].syspath)];
  int include;
  int parent_node;
  int added = 0;
  int node;
  int rc;

  if (real_scan == NULL) real_scan = next_symbol("udev_enumerate_scan_devices");
  rc = real_scan != NULL ? real_scan(enumerate) : -1;
  if (state == NULL) return rc;
  pthread_mutex_lock(&enumerate_lock);
  parent_node = state->parent_node;
  include = !state->real_parent && (state->filtered ? state->matched : parent_node >= 0);
  pthread_mutex_unlock(&enumerate_lock);
  for (node = 0; node < PAD_MAX; node++) {
    struct pad pad;

    names[2 * node][0] = '\0';
    names[2 * node + 1][0] = '\0';
    if (!include || (parent_node >= 0 && parent_node != node)) continue;
    if (parent_node >= 0 && snapshot_pad(node, 1, &pad)) {
      memcpy(names[2 * node], pad.syspath, sizeof(names[0]));
      added++;
    }
    if (snapshot_pad(node, 0, &pad)) {
      memcpy(names[2 * node + 1], pad.syspath, sizeof(names[0]));
      added++;
    }
  }
  pthread_mutex_lock(&enumerate_lock);
  memcpy(state->names, names, sizeof(names));
  state->scanned = 1;
  state->real_listed = rc == 0 && parent_node < 0;
  state->real_head = NULL;
  pthread_mutex_unlock(&enumerate_lock);
  if (added > 0 && rc < 0) rc = 0;
  return rc;
}

static void *next_pad_entry(struct enumerate *state, int from) {
  void *entry;
  int slot;

  pthread_mutex_lock(&enumerate_lock);
  for (slot = from; slot < ENTRY_MAX && state->names[slot][0] == '\0'; slot++) {
  }
  entry = slot < ENTRY_MAX ? (void *)state->names[slot] : state->real_head;
  pthread_mutex_unlock(&enumerate_lock);
  return entry;
}

void *udev_enumerate_get_list_entry(void *enumerate) {
  struct enumerate *state = enumerate_state(enumerate);
  void *head = NULL;
  int own;
  int real_listed;

  if (state == NULL) return real_get_list_entry(enumerate);
  pthread_mutex_lock(&enumerate_lock);
  own = state->scanned && (state->matched || state->parent_node >= 0);
  real_listed = state->real_listed;
  pthread_mutex_unlock(&enumerate_lock);
  if (!own) return real_get_list_entry(enumerate);
  if (real_listed) head = real_get_list_entry(enumerate);
  pthread_mutex_lock(&enumerate_lock);
  state->real_head = head;
  pthread_mutex_unlock(&enumerate_lock);
  return next_pad_entry(state, 0);
}

void *udev_list_entry_get_next(void *entry) {
  static void *(*real_get)(void *);
  struct enumerate *state;
  struct handle *handle;
  size_t index;
  int slot;

  if ((state = entry_state(entry, &slot)) != NULL) return next_pad_entry(state, slot + 1);
  if ((handle = property_handle(entry, &index)) != NULL) return next_property(handle, index + 1);
  if (real_get == NULL) real_get = next_symbol("udev_list_entry_get_next");
  return real_get != NULL ? real_get(entry) : NULL;
}

void *udev_list_entry_get_by_name(void *entry, const char *name) {
  static void *(*real_get)(void *, const char *);
  struct enumerate *state;
  struct handle *handle;
  size_t index;
  int slot;

  if ((state = entry_state(entry, &slot)) != NULL) {
    if (name == NULL) return NULL;
    pthread_mutex_lock(&enumerate_lock);
    for (slot = 0; slot < ENTRY_MAX && (state->names[slot][0] == '\0' || strcmp(state->names[slot], name) != 0);
         slot++) {
    }
    entry = slot < ENTRY_MAX ? (void *)state->names[slot] : state->real_head;
    pthread_mutex_unlock(&enumerate_lock);
    if (entry == NULL || slot < ENTRY_MAX) return entry;
  } else if ((handle = property_handle(entry, &index)) != NULL) {
    for (index = 0; index < PROPERTY_COUNT; index++)
      if (name != NULL && strcmp(property_keys[index], name) == 0 && pad_property(&handle->info, name) != NULL)
        return &handle->properties[index];
    return NULL;
  }
  if (real_get == NULL) real_get = next_symbol("udev_list_entry_get_by_name");
  return real_get != NULL ? real_get(entry, name) : NULL;
}

const char *udev_list_entry_get_name(void *entry) {
  static const char *(*real_get)(void *);
  size_t index;
  int slot;

  if (entry_state(entry, &slot) != NULL) return entry;
  if (property_handle(entry, &index) != NULL) return property_keys[index];
  if (real_get == NULL) real_get = next_symbol("udev_list_entry_get_name");
  return real_get != NULL ? real_get(entry) : NULL;
}

const char *udev_list_entry_get_value(void *entry) {
  static const char *(*real_get)(void *);
  struct handle *handle;
  size_t index;
  int slot;

  if (entry_state(entry, &slot) != NULL) return "";
  if ((handle = property_handle(entry, &index)) != NULL) return pad_property(&handle->info, property_keys[index]);
  if (real_get == NULL) real_get = next_symbol("udev_list_entry_get_value");
  return real_get != NULL ? real_get(entry) : NULL;
}
