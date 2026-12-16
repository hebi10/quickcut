"""QuickCut test subscription boundary. No credentials or deployment configuration."""

PRODUCT = "quickcut_ad_free"


def verify(play, database, account, token, now):
    return {"status": "retry"}
