#pragma once
#include <iostream>
void TestLog(const char* format, ...);
#define RT_LOGF(tag, ...) TestLog(__VA_ARGS__)
#define RT_LOG(tag) std::cout
