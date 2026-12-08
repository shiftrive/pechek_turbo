#ifndef PECHEK_LWIP_CC_H
#define PECHEK_LWIP_CC_H

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>

#define BYTE_ORDER LITTLE_ENDIAN
#define LWIP_PLATFORM_DIAG(args) do { printf args; } while (0)
#define LWIP_PLATFORM_ASSERT(message) do { fputs(message, stderr); abort(); } while (0)
uint32_t pechek_lwip_random(void);
#define LWIP_RAND() pechek_lwip_random()

#endif
