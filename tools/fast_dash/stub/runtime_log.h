#pragma once
void TestLog(const char* format, ...);
#define RT_LOGF(tag, ...) TestLog(__VA_ARGS__)
