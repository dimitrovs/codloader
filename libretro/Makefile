# Builds the codloader libretro core.
#
# Needs JNI headers (a JDK). The core dlopens libjvm.so at runtime, so there
# is no link-time dependency on the JVM.

CORE    := codloader_libretro.so
CC      ?= cc
JAVA_HOME ?= $(shell dirname $$(dirname $$(readlink -f $$(command -v javac))))

CFLAGS  += -O2 -Wall -Wextra -fPIC -fvisibility=hidden \
           -I"$(JAVA_HOME)/include" -I"$(JAVA_HOME)/include/linux"
LDFLAGS += -shared -Wl,--no-undefined
LDLIBS  += -ldl

all: $(CORE)

$(CORE): codloader_libretro.c libretro.h
	$(CC) $(CFLAGS) $(LDFLAGS) -o $@ codloader_libretro.c $(LDLIBS)

clean:
	rm -f $(CORE)

.PHONY: all clean
