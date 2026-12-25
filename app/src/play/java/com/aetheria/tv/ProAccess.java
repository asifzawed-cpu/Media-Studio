package com.aetheria.tv;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.android.billingclient.api.QueryProductDetailsResult;

import org.json.JSONObject;

import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Free 30-day trial, then the Pro upgrade. Two ways to upgrade:
 *  1. Google Play Billing (product PRODUCT_ID, one-time purchase).
 *  2. Owner approval: the app shows a request code; the owner signs it with the private key
 *     they keep (tools/make_unlock_code.py) and sends back the signature, which the app checks here.
 * Only the PUBLIC key lives in the app. The private key never goes into the repo or the chat.
 */
public class ProAccess {
    static final String PRODUCT_ID = "aetheria_pro";
    static final long TRIAL_MS = 30L * 24 * 60 * 60 * 1000;
    // Owner's public key: base64 of the DER (X.509) P-256 key from tools/README.md. Empty = owner approval off.
    static final String OWNER_PUBKEY_B64 = "";
    private static final String PREFS = "aet_pro";

    interface Listener { void onChanged(); }

    private final Activity activity;
    private final SharedPreferences prefs;
    private final Listener listener;
    private BillingClient billing;
    private String priceText = "";
    private ProductDetails product;

    ProAccess(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;
        this.prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains("trialStart")) prefs.edit().putLong("trialStart", System.currentTimeMillis()).apply();
        connectBilling();
    }

    boolean isUnlocked() { return prefs.getBoolean("unlocked", false); }

    long daysLeft() {
        long end = prefs.getLong("trialStart", System.currentTimeMillis()) + TRIAL_MS;
        long ms = end - System.currentTimeMillis();
        return Math.max(0, (ms + 86_400_000L - 1) / 86_400_000L);
    }

    String requestCode() {
        String c = prefs.getString("requestCode", null);
        if (c == null) {
            c = UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
            prefs.edit().putString("requestCode", c).apply();
        }
        return c;
    }

    /** JSON for the page: trial, unlock state, price text, request code. */
    String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("unlocked", isUnlocked());
            o.put("daysLeft", daysLeft());
            o.put("expired", !isUnlocked() && daysLeft() == 0);
            o.put("price", priceText);
            o.put("requestCode", requestCode());
            o.put("ownerApproval", !OWNER_PUBKEY_B64.isEmpty());
            o.put("playBuild", true);
            return o.toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** Checks the owner's signature of the request code. */
    boolean useUnlockCode(String code) {
        try {
            if (OWNER_PUBKEY_B64.isEmpty() || code == null) return false;
            byte[] keyBytes = Base64.decode(OWNER_PUBKEY_B64, Base64.DEFAULT);
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(keyBytes));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(key);
            s.update(requestCode().getBytes("UTF-8"));
            byte[] sig = Base64.decode(code.trim(), Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
            if (s.verify(sig)) { grant(); return true; }
        } catch (Exception e) {
            // a bad code is simply not accepted
        }
        return false;
    }

    private void grant() {
        prefs.edit().putBoolean("unlocked", true).apply();
        listener.onChanged();
    }

    private void connectBilling() {
        billing = BillingClient.newBuilder(activity)
                .setListener((result, purchases) -> {
                    if (result.getResponseCode() == BillingClient.BillingResponseCode.OK && purchases != null) {
                        for (Purchase p : purchases) handlePurchase(p);
                    }
                })
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .build();
        billing.startConnection(new BillingClientStateListener() {
            @Override public void onBillingSetupFinished(BillingResult result) {
                if (result.getResponseCode() == BillingClient.BillingResponseCode.OK) {
                    loadProduct();
                    restore(false);
                }
            }
            @Override public void onBillingServiceDisconnected() { }
        });
    }

    private void loadProduct() {
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(
                        QueryProductDetailsParams.Product.newBuilder()
                                .setProductId(PRODUCT_ID)
                                .setProductType(BillingClient.ProductType.INAPP)
                                .build()))
                .build();
        billing.queryProductDetailsAsync(params, (result, res) -> {
            if (result.getResponseCode() != BillingClient.BillingResponseCode.OK) return;
            List<ProductDetails> list = res.getProductDetailsList();
            if (list.isEmpty()) return;
            product = list.get(0);
            List<ProductDetails.OneTimePurchaseOfferDetails> offers = product.getOneTimePurchaseOfferDetailsList();
            if (offers != null && !offers.isEmpty()) priceText = offers.get(0).getFormattedPrice();
            listener.onChanged();
        });
    }

    /** Starts Google Play's purchase sheet. */
    void buy() {
        if (product == null) { listener.onChanged(); return; }
        List<ProductDetails.OneTimePurchaseOfferDetails> offers = product.getOneTimePurchaseOfferDetailsList();
        if (offers == null || offers.isEmpty()) return;
        BillingFlowParams params = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(
                        BillingFlowParams.ProductDetailsParams.newBuilder()
                                .setProductDetails(product)
                                .setOfferToken(offers.get(0).getOfferToken())
                                .build()))
                .build();
        activity.runOnUiThread(() -> billing.launchBillingFlow(activity, params));
    }

    /** Checks Play for an earlier purchase (new install, reinstall, another phone). */
    void restore(boolean notifyIfNone) {
        if (billing == null || !billing.isReady()) return;
        billing.queryPurchasesAsync(QueryPurchasesParams.newBuilder()
                .setProductType(BillingClient.ProductType.INAPP).build(), (result, purchases) -> {
            if (result.getResponseCode() != BillingClient.BillingResponseCode.OK) return;
            boolean found = false;
            for (Purchase p : purchases) {
                if (p.getProducts().contains(PRODUCT_ID) && p.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                    found = true;
                    handlePurchase(p);
                }
            }
            if (!found && notifyIfNone) listener.onChanged();
        });
    }

    private void handlePurchase(Purchase p) {
        if (p.getPurchaseState() != Purchase.PurchaseState.PURCHASED) return;
        if (!p.getProducts().contains(PRODUCT_ID)) return;
        if (!p.isAcknowledged()) {
            billing.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder()
                    .setPurchaseToken(p.getPurchaseToken()).build(), r -> { });
        }
        grant();
    }
}
