#include "camera_white_balance.h"

#include <cstdlib>
#include <iostream>

namespace {

int g_checks = 0;

void expect(bool condition, const char *description)
{
    ++g_checks;
    if (!condition) {
        std::cerr << "FAIL: " << description << '\n';
        std::exit(1);
    }
}

// Read from the board during bring-up with automatic white balance settled.
constexpr camera_awb_gains_t kSettled{0x0563, 0x0400, 0x0699};
constexpr camera_awb_gains_t kUncorrected{0x0400, 0x0400, 0x0400};
constexpr camera_awb_gains_t kUnread{0, 0, 0};

void test_settled()
{
    expect(camera_awb_settled(&kSettled, &kSettled), "steady corrected gains are settled");
    const camera_awb_gains_t close{0x0580, 0x0400, 0x0680};
    expect(camera_awb_settled(&kSettled, &close), "a small drift is settled");
    expect(!camera_awb_settled(&kUncorrected, &kUncorrected),
           "steady but uncorrected gains are the green photo, not settled");
    expect(!camera_awb_settled(&kUncorrected, &kSettled), "a large jump is not settled");
    const camera_awb_gains_t moving{0x0563, 0x0400, 0x0560};
    expect(!camera_awb_settled(&moving, &kSettled), "blue alone still moving is not settled");
    const camera_awb_gains_t tungsten{0x0400, 0x0410, 0x0900};
    expect(camera_awb_settled(&tungsten, &tungsten), "warm light may need only blue gain");
    const camera_awb_gains_t scaled{0x0ac6, 0x0800, 0x0d32};
    expect(camera_awb_settled(&kSettled, &scaled), "only the ratios to green matter");
    const camera_awb_gains_t largest{0xffff, 0xffff, 0xffff};
    expect(!camera_awb_settled(&largest, &largest), "the largest readings do not overflow");
}

void test_waiting_is_bounded()
{
    expect(!camera_awb_should_wait(&kSettled, &kSettled, 0, 3000), "a settled photo is kept");
    expect(camera_awb_should_wait(&kUncorrected, &kUncorrected, 0, 3000),
           "an uncorrected photo waits for another frame");
    expect(camera_awb_should_wait(&kUnread, &kSettled, 0, 3000),
           "with no earlier reading one more frame confirms the gains");
    expect(camera_awb_should_wait(&kUncorrected, &kUncorrected,
                                  CAMERA_AWB_MAX_EXTRA_FRAMES - 1U, 3000),
           "the last extra frame is allowed");
    expect(!camera_awb_should_wait(&kUncorrected, &kUncorrected,
                                   CAMERA_AWB_MAX_EXTRA_FRAMES, 3000),
           "the photo is kept after the last extra frame");
    expect(!camera_awb_should_wait(&kUncorrected, &kUncorrected, 0,
                                   CAMERA_AWB_MIN_REMAINING_MS - 1U),
           "the photo is kept when time is short");
    expect(!camera_awb_should_wait(&kSettled, &kUnread, 0, 3000),
           "a failed register read never costs a frame");
}

}  // namespace

int main()
{
    test_settled();
    test_waiting_is_bounded();
    std::cout << "camera white balance: " << g_checks << " checks passed\n";
    return 0;
}
