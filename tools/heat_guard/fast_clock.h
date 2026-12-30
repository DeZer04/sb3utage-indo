// Included before everything in heat_guard.cpp and its test: a steady clock that the test moves.
#pragma once
#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <filesystem>
#include <fstream>
#include <functional>
#include <future>
#include <iostream>
#include <map>
#include <mutex>
#include <optional>
#include <set>
#include <shared_mutex>
#include <sstream>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>
extern long long g_testMs;
namespace std::chrono {
struct test_clock {
    using duration = milliseconds;
    using rep = duration::rep;
    using period = duration::period;
    using time_point = chrono::time_point<test_clock>;
    static constexpr bool is_steady = true;
    static time_point now() { return time_point(milliseconds(g_testMs)); }
};
} // namespace std::chrono
#define steady_clock test_clock
