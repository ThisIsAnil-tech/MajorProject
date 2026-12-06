"""Create the first admin account (admins then create responders via the API).

Usage (from backend/):  python -m scripts.create_admin "Admin Name" +919900000000
The password is read from the terminal, never from the command line.
"""

import asyncio
import getpass
import sys
from datetime import UTC, datetime

from app.core.db import close_client, ensure_indexes, get_db
from app.core.security import hash_password


async def main(name: str, phone: str) -> None:
    password = getpass.getpass("Password (min 8 chars): ")
    if len(password) < 8:
        sys.exit("Password too short")
    db = get_db()
    await ensure_indexes(db)
    if await db.users.find_one({"phone": phone}):
        sys.exit("That phone number already has an account")
    await db.users.insert_one(
        {
            "name": name,
            "phone": phone,
            "password_hash": hash_password(password),
            "role": "admin",
            "created_at": datetime.now(UTC),
            "disabled": False,
        }
    )
    await close_client()
    print(f"Admin {name} created")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    asyncio.run(main(sys.argv[1], sys.argv[2]))
