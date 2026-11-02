import Foundation
import StoreKit

/// StoreKit 2 premium subscription (product id must exist in App Store Connect).
@MainActor
final class StoreKitManager: ObservableObject {
    static let productId = "chess_review_premium_monthly"

    @Published private(set) var isPremium = false
    @Published private(set) var product: Product?

    func start() async {
        await refreshEntitlements()
        product = try? await Product.products(for: [Self.productId]).first
        Task {
            for await update in Transaction.updates {
                if case .verified(let tx) = update {
                    await tx.finish()
                    await refreshEntitlements()
                }
            }
        }
    }

    func purchase() async {
        guard let product else { return }
        do {
            let result = try await product.purchase()
            if case .success(let verification) = result, case .verified(let tx) = verification {
                await tx.finish()
                await refreshEntitlements()
            }
        } catch {
            // Surface via UI later
        }
    }

    private func refreshEntitlements() async {
        var active = false
        for await result in Transaction.currentEntitlements {
            if case .verified(let tx) = result, tx.productID == Self.productId {
                active = true
                break
            }
        }
        isPremium = active
    }
}
