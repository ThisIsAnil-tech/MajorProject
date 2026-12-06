from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict

_DEV_JWT = "dev-only-insecure-secret-change-me-0123456789"  # noqa: S105
_DEV_GATEWAY = "dev-only-gateway-token"  # noqa: S105
# 32 zero bytes, base64. Development only.
_DEV_KEK = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_env: str = "development"
    mongodb_uri: str = "mongodb://localhost:27017"
    mongodb_db: str = "guardiantour"
    jwt_secret: str = _DEV_JWT
    jwt_expire_minutes: int = 60 * 24 * 7
    sms_gateway_token: str = _DEV_GATEWAY
    # Phone number (E.164) of the SMS gateway phone/provider that receives Tier-2 SOS SMS.
    sms_gateway_number: str = ""
    # base64 of 32 random bytes; encrypts device HMAC keys at rest (AES-256-GCM)
    key_encryption_key: str = _DEV_KEK
    cors_origins: str = "http://localhost:5173"
    # Time zone used in SMS texts sent to emergency contacts
    display_timezone: str = "Asia/Kolkata"
    # How contact SMS are sent: "gateway" (queued for the gateway phone) or "console" (log only, for development)
    notify_provider: str = "gateway"

    # SOS acceptance rules (docs/sos-protocol.md §5)
    sos_max_future_s: int = 5 * 60
    sos_max_age_s: int = 24 * 60 * 60
    sos_rate_limit_per_min: int = 10

    # Risk engine
    open_meteo_url: str = "https://api.open-meteo.com/v1/forecast"
    weather_cache_minutes: int = 30
    risk_history_radius_km: float = 5.0
    risk_history_days: int = 365

    @property
    def cors_origin_list(self) -> list[str]:
        return [o.strip() for o in self.cors_origins.split(",") if o.strip()]

    def check_production_secrets(self) -> None:
        if self.app_env != "production":
            return
        insecure = {
            "JWT_SECRET": self.jwt_secret == _DEV_JWT or len(self.jwt_secret) < 32,
            "SMS_GATEWAY_TOKEN": self.sms_gateway_token == _DEV_GATEWAY,
            "KEY_ENCRYPTION_KEY": self.key_encryption_key == _DEV_KEK,
        }
        bad = [k for k, v in insecure.items() if v]
        if bad:
            raise RuntimeError(f"Refusing to start in production with insecure settings: {', '.join(bad)}")


@lru_cache
def get_settings() -> Settings:
    return Settings()
