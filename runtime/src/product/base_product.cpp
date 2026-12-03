#include "runtime_product.h"

namespace RuntimeProduct {

const Descriptor& Active() noexcept {
    static constexpr Descriptor descriptor{
        Kind::BaseGame,
        "SB3:Utage",
    };
    return descriptor;
}

} // namespace RuntimeProduct
