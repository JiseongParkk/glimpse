"""How a member is shown to the other members of an album (design S06 "업로더").

Glimpse keeps no profile of its own. When someone creates or joins an album,
the part of their sign-in email before "@" is stored on their membership as
displayName. It is read from Cognito with the caller's own access token
(GetUser), so the client cannot choose someone else's name and the Lambda
needs no extra IAM permission. Members of an album already invited each other,
so this shows them no more than they know.
"""

import json
import logging

from botocore.exceptions import BotoCoreError, ClientError

from . import aws

logger = logging.getLogger("glimpse")

DISPLAY_NAME_MAX_LENGTH = 30


def display_name(request):
    """The caller's display name, or None if it cannot be found right now.

    Never raises: a missing name must not stop anyone from creating or joining an album.
    """
    token = request.access_token
    if not token:
        return None
    try:
        attributes = aws.cognito().get_user(AccessToken=token).get("UserAttributes", [])
    except (ClientError, BotoCoreError) as error:
        code = error.response["Error"]["Code"] if isinstance(error, ClientError) else type(error).__name__
        logger.warning(json.dumps({"event": "display_name_unavailable", "error": code}))
        return None
    email = next((a.get("Value") for a in attributes if a.get("Name") == "email"), "") or ""
    name = email.split("@", 1)[0].strip()
    return name[:DISPLAY_NAME_MAX_LENGTH] or None
