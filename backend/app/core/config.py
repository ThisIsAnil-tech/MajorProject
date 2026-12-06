from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=".env", extra="ignore")

    app_env: str = "development"
    mongodb_uri: str = "mongodb://localhost:27017"
    mongodb_db: str = "guardiantour"
    jwt_secret: str = "dev-only-insecure-secret-change-me"  # noqa: S105
    jwt_expire_minutes: int = 60 * 24 * 7
    sms_gateway_token: str = "dev-only-gateway-token"  # noqa: S105
    cors_origins: str = "http://localhost:5173"

    @property
    def cors_origin_list(self) -> list[str]:
        return [o.strip() for o in self.cors_origins.split(",") if o.strip()]


@lru_cache
def get_settings() -> Settings:
    return Settings()
