#pragma once
#include <stdlib.h>
void uxplay_exit_at(int code, const char *file, int line);
#define exit(c) uxplay_exit_at((c), __FILE__, __LINE__)
