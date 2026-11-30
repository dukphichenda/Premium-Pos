import asyncio
import json
import logging
import os
import time
from datetime import datetime, timezone
import requests
from flask import Blueprint, jsonify, request
from config import Config
from database import execute, execute_returning_id, get_db_cursor, query_all, query_one
from routes.mobile_api import mobile_auth_required

logger = logging.getLogger('inflow.chat_control')

chat_control_bp = Blueprint('chat_control', __name__)

_SCHEMA_READY = False


def ensure_chat_schema():
    global _SCHEMA_READY
    if _SCHEMA_READY:
        return
    with get_db_cursor(commit=True) as cur:
        cur.execute("""
            CREATE TABLE IF NOT EXISTS chat_accounts (
                id SERIAL PRIMARY KEY,
                platform VARCHAR(32) NOT NULL,
                account_type VARCHAR(32) NOT NULL,
                external_account_id VARCHAR(128) DEFAULT '',
                display_name VARCHAR(255) NOT NULL,
                handle VARCHAR(255) DEFAULT '',
                avatar_url TEXT DEFAULT '',
                credentials_json TEXT DEFAULT '{}',
                is_active BOOLEAN DEFAULT TRUE,
                last_synced_at TIMESTAMP,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            );
        """)
        cur.execute("""
            CREATE TABLE IF NOT EXISTS chat_conversations (
                id SERIAL PRIMARY KEY,
                account_id INTEGER REFERENCES chat_accounts(id) ON DELETE CASCADE,
                platform VARCHAR(32) NOT NULL,
                external_chat_id VARCHAR(128) NOT NULL,
                participant_id VARCHAR(128) DEFAULT '',
                participant_name VARCHAR(255) NOT NULL,
                participant_handle VARCHAR(255) DEFAULT '',
                participant_phone VARCHAR(64) DEFAULT '',
                participant_avatar TEXT DEFAULT '',
                customer_id INTEGER,
                last_message_text TEXT DEFAULT '',
                last_message_dir VARCHAR(16) DEFAULT 'in',
                last_message_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                unread_count INTEGER DEFAULT 0,
                updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                UNIQUE(account_id, external_chat_id)
            );
        """)
        cur.execute("""
            CREATE INDEX IF NOT EXISTS idx_chat_conv_last_msg
            ON chat_conversations(last_message_at DESC);
        """)
        cur.execute("""
            CREATE TABLE IF NOT EXISTS chat_messages (
                id SERIAL PRIMARY KEY,
                conversation_id INTEGER REFERENCES chat_conversations(id) ON DELETE CASCADE,
                external_msg_id VARCHAR(196) DEFAULT '',
                direction VARCHAR(16) NOT NULL DEFAULT 'in',
                sender_name VARCHAR(255) DEFAULT '',
                message_text TEXT DEFAULT '',
                media_url TEXT DEFAULT '',
                media_type VARCHAR(32) DEFAULT '',
                sent_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
                created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
            );
        """)
        cur.execute("""
            CREATE UNIQUE INDEX IF NOT EXISTS idx_chat_msg_dedup
            ON chat_messages(conversation_id, external_msg_id)
            WHERE external_msg_id <> '';
        """)
        cur.execute("""
            CREATE INDEX IF NOT EXISTS idx_chat_msg_conv_time
            ON chat_messages(conversation_id, sent_at ASC, id ASC);
        """)
        # Google Chat feature columns (safe idempotent migrations)
        cur.execute("ALTER TABLE chat_conversations ADD COLUMN IF NOT EXISTS is_pinned BOOLEAN DEFAULT FALSE;")
        cur.execute("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS reply_to_text TEXT DEFAULT '';")
        cur.execute("ALTER TABLE chat_messages ADD COLUMN IF NOT EXISTS reactions_json TEXT DEFAULT '{}';")
    _SCHEMA_READY = True


def _fb_verify_token():
    raw = getattr(Config, 'SECRET_KEY', None) or 'inflow_chat_verify_2026'
    import hashlib
    return 'inflow_fb_' + hashlib.sha1(raw.encode('utf-8')).hexdigest()[:14]


def _public_base_url():
    host = request.host_url.rstrip('/')
    if '127.0.0.1' in host or 'localhost' in host:
        return host
    return host.replace('http://', 'https://')


def _fmt_time_short(dt):
    if not dt:
        return ''
    if isinstance(dt, str):
        try:
            dt = datetime.fromisoformat(dt.replace('Z', '+00:00'))
        except Exception:
            return dt[:16]
    if getattr(dt, 'tzinfo', None) is not None:
        dt = dt.astimezone().replace(tzinfo=None)
    now = datetime.now()
    if dt.date() == now.date():
        return dt.strftime('%H:%M')
    if (now.date() - dt.date()).days == 1:
        return 'Yesterday'
    if dt.year == now.year:
        return dt.strftime('%d %b')
    return dt.strftime('%d %b %y')


def _fmt_iso(dt):
    if not dt:
        return ''
    if hasattr(dt, 'isoformat'):
        return dt.isoformat()
    return str(dt)


def _upsert_conversation_and_message(
    account_id,
    platform,
    external_chat_id,
    participant_name,
    participant_id='',
    participant_handle='',
    participant_phone='',
    participant_avatar='',
    external_msg_id='',
    direction='in',
    sender_name='',
    message_text='',
    media_url='',
    media_type='',
    sent_at=None,
    increment_unread=False,
):
    ensure_chat_schema()
    if sent_at is None:
        sent_at = datetime.now()
    elif isinstance(sent_at, datetime) and sent_at.tzinfo is not None:
        sent_at = sent_at.astimezone(timezone.utc).replace(tzinfo=None)

    preview = (message_text or '').strip()
    if not preview and media_type:
        preview = f"[{media_type.capitalize()}]"

    with get_db_cursor(commit=True) as cur:
        cur.execute("""
            INSERT INTO chat_conversations (
                account_id, platform, external_chat_id, participant_id,
                participant_name, participant_handle, participant_phone, participant_avatar,
                last_message_text, last_message_dir, last_message_at, unread_count, updated_at
            ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, CURRENT_TIMESTAMP)
            ON CONFLICT (account_id, external_chat_id) DO UPDATE SET
                participant_name = CASE WHEN EXCLUDED.participant_name <> '' AND EXCLUDED.participant_name <> 'Customer' THEN EXCLUDED.participant_name ELSE chat_conversations.participant_name END,
                participant_id = CASE WHEN EXCLUDED.participant_id <> '' THEN EXCLUDED.participant_id ELSE chat_conversations.participant_id END,
                participant_handle = CASE WHEN EXCLUDED.participant_handle <> '' THEN EXCLUDED.participant_handle ELSE chat_conversations.participant_handle END,
                participant_phone = CASE WHEN EXCLUDED.participant_phone <> '' THEN EXCLUDED.participant_phone ELSE chat_conversations.participant_phone END,
                participant_avatar = CASE WHEN EXCLUDED.participant_avatar <> '' THEN EXCLUDED.participant_avatar ELSE chat_conversations.participant_avatar END,
                last_message_text = CASE WHEN EXCLUDED.last_message_at >= chat_conversations.last_message_at AND EXCLUDED.last_message_text <> '' THEN EXCLUDED.last_message_text ELSE chat_conversations.last_message_text END,
                last_message_dir = CASE WHEN EXCLUDED.last_message_at >= chat_conversations.last_message_at THEN EXCLUDED.last_message_dir ELSE chat_conversations.last_message_dir END,
                last_message_at = GREATEST(chat_conversations.last_message_at, EXCLUDED.last_message_at),
                unread_count = CASE WHEN %s THEN chat_conversations.unread_count + 1 ELSE chat_conversations.unread_count END,
                updated_at = CURRENT_TIMESTAMP
            RETURNING id;
        """, (
            account_id, platform, str(external_chat_id), str(participant_id or ''),
            participant_name or 'Customer', participant_handle or '', participant_phone or '', participant_avatar or '',
            preview, direction, sent_at, 1 if increment_unread else 0,
            bool(increment_unread)
        ))
        conv_id = cur.fetchone()['id']

        if preview or media_url:
            if external_msg_id:
                cur.execute("""
                    INSERT INTO chat_messages (
                        conversation_id, external_msg_id, direction, sender_name,
                        message_text, media_url, media_type, sent_at
                    ) VALUES (%s, %s, %s, %s, %s, %s, %s, %s)
                    ON CONFLICT (conversation_id, external_msg_id) WHERE external_msg_id <> ''
                    DO NOTHING;
                """, (
                    conv_id, str(external_msg_id), direction, sender_name or '',
                    message_text or '', media_url or '', media_type or '', sent_at
                ))
            else:
                cur.execute("""
                    INSERT INTO chat_messages (
                        conversation_id, external_msg_id, direction, sender_name,
                        message_text, media_url, media_type, sent_at
                    ) VALUES (%s, '', %s, %s, %s, %s, %s, %s);
                """, (
                    conv_id, direction, sender_name or '',
                    message_text or '', media_url or '', media_type or '', sent_at
                ))
    return conv_id


# ==============================================================================
# 1. UNIFIED INBOX & ACCOUNTS ENDPOINTS (MOBILE + WEB)
# ==============================================================================

@chat_control_bp.route('/api/mobile/chat/accounts', methods=['GET'])
@mobile_auth_required
def api_chat_accounts():
    ensure_chat_schema()
    rows = query_all("""
        SELECT id, platform, account_type, external_account_id, display_name, handle, avatar_url, is_active, last_synced_at
        FROM chat_accounts
        WHERE is_active = TRUE
        ORDER BY id ASC
    """)
    return jsonify({
        'success': True,
        'fb_webhook_url': f"{_public_base_url()}/api/mobile/chat/webhook/facebook",
        'fb_verify_token': _fb_verify_token(),
        'accounts': [
            {
                'id': r['id'],
                'platform': r['platform'],
                'account_type': r['account_type'],
                'external_account_id': r.get('external_account_id') or '',
                'display_name': r['display_name'],
                'handle': r.get('handle') or '',
                'avatar_url': r.get('avatar_url') or '',
                'last_synced': _fmt_time_short(r.get('last_synced_at')),
            }
            for r in rows
        ]
    })


@chat_control_bp.route('/api/mobile/chat/accounts/<int:acc_id>/delete', methods=['POST'])
@mobile_auth_required
def api_chat_account_delete(acc_id):
    ensure_chat_schema()
    execute("DELETE FROM chat_accounts WHERE id = %s", (acc_id,))
    return jsonify({'success': True, 'message': 'Disconnected chat account'})


@chat_control_bp.route('/api/mobile/chat/inbox', methods=['GET'])
@mobile_auth_required
def api_chat_inbox():
    """Return ALL conversations across Telegram + Facebook Page mixed & sorted newest-first."""
    ensure_chat_schema()
    platform_filter = (request.args.get('platform') or 'all').strip().lower()
    unread_only = (request.args.get('unread') or '').strip() in ('1', 'true')
    q = (request.args.get('q') or '').strip()
    do_sync = (request.args.get('sync') or '').strip() in ('1', 'true')

    if do_sync:
        try:
            _sync_all_active_accounts(limit_per_account=20)
        except Exception as se:
            logger.warning(f"Background sync warning: {se}")

    where = ["a.is_active = TRUE"]
    params = []
    pinned_only = (request.args.get('pinned') or '').strip() in ('1', 'true')
    if platform_filter in ('telegram', 'facebook'):
        where.append("c.platform = %s")
        params.append(platform_filter)
    if unread_only:
        where.append("c.unread_count > 0")
    if pinned_only:
        where.append("COALESCE(c.is_pinned, FALSE) = TRUE")
    if q:
        sp = f"%{q}%"
        where.append("(c.participant_name ILIKE %s OR c.participant_handle ILIKE %s OR c.last_message_text ILIKE %s)")
        params.extend([sp, sp, sp])

    rows = query_all(f"""
        SELECT
            c.*,
            a.display_name as account_name,
            a.account_type as account_type
        FROM chat_conversations c
        JOIN chat_accounts a ON c.account_id = a.id
        WHERE {' AND '.join(where)}
        ORDER BY COALESCE(c.is_pinned, FALSE) DESC, c.last_message_at DESC, c.id DESC
        LIMIT 120
    """, tuple(params))

    acc_count_row = query_one("SELECT COUNT(*) as cnt FROM chat_accounts WHERE is_active = TRUE")
    unread_row = query_one("""
        SELECT COALESCE(SUM(c.unread_count), 0) as total_unread
        FROM chat_conversations c
        JOIN chat_accounts a ON c.account_id = a.id
        WHERE a.is_active = TRUE
    """)

    return jsonify({
        'success': True,
        'connected_accounts_count': int((acc_count_row or {}).get('cnt') or 0),
        'total_unread': int((unread_row or {}).get('total_unread') or 0),
        'conversations': [
            {
                'id': r['id'],
                'account_id': r['account_id'],
                'account_name': r.get('account_name') or '',
                'platform': r['platform'],
                'external_chat_id': r['external_chat_id'],
                'participant_name': r['participant_name'] or 'Customer',
                'participant_handle': r.get('participant_handle') or '',
                'participant_phone': r.get('participant_phone') or '',
                'participant_avatar': r.get('participant_avatar') or '',
                'last_message_text': r.get('last_message_text') or '',
                'last_message_dir': r.get('last_message_dir') or 'in',
                'last_message_time': _fmt_time_short(r.get('last_message_at')),
                'last_message_iso': _fmt_iso(r.get('last_message_at')),
                'unread_count': int(r.get('unread_count') or 0),
                'is_pinned': bool(r.get('is_pinned') or False),
            }
            for r in rows
        ]
    })


@chat_control_bp.route('/api/mobile/chat/conversations/<int:conv_id>/pin', methods=['POST'])
@mobile_auth_required
def api_chat_toggle_pin(conv_id):
    ensure_chat_schema()
    row = query_one("SELECT is_pinned FROM chat_conversations WHERE id = %s", (conv_id,))
    if not row:
        return jsonify({'success': False, 'error': 'Conversation not found'}), 404
    new_val = not bool(row.get('is_pinned') or False)
    execute("UPDATE chat_conversations SET is_pinned = %s WHERE id = %s", (new_val, conv_id))
    return jsonify({'success': True, 'is_pinned': new_val})


@chat_control_bp.route('/api/mobile/chat/conversations/<int:conv_id>/unread', methods=['POST'])
@mobile_auth_required
def api_chat_mark_unread(conv_id):
    ensure_chat_schema()
    execute("UPDATE chat_conversations SET unread_count = GREATEST(unread_count, 1) WHERE id = %s", (conv_id,))
    return jsonify({'success': True})


@chat_control_bp.route('/api/mobile/chat/messages/<int:msg_id>/react', methods=['POST'])
@mobile_auth_required
def api_chat_react_message(msg_id):
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    emoji = (data.get('emoji') or '').strip()[:12]
    if not emoji:
        return jsonify({'success': False, 'error': 'Emoji required'}), 400
    row = query_one("SELECT reactions_json FROM chat_messages WHERE id = %s", (msg_id,))
    if not row:
        return jsonify({'success': False, 'error': 'Message not found'}), 404
    try:
        rx = json.loads(row.get('reactions_json') or '{}')
        if not isinstance(rx, dict):
            rx = {}
    except Exception:
        rx = {}
    if emoji in rx:
        del rx[emoji]
    else:
        rx[emoji] = 1
    execute("UPDATE chat_messages SET reactions_json = %s WHERE id = %s", (json.dumps(rx), msg_id))
    return jsonify({'success': True, 'reactions': rx})


@chat_control_bp.route('/api/mobile/chat/conversations/<int:conv_id>/messages', methods=['GET'])
@mobile_auth_required
def api_chat_messages(conv_id):
    ensure_chat_schema()
    conv = query_one("""
        SELECT c.*, a.display_name as account_name, a.account_type, a.credentials_json, a.external_account_id
        FROM chat_conversations c
        JOIN chat_accounts a ON c.account_id = a.id
        WHERE c.id = %s
    """, (conv_id,))
    if not conv:
        return jsonify({'success': False, 'error': 'Conversation not found'}), 404

    if (request.args.get('sync') or '') in ('1', 'true'):
        try:
            _sync_single_conversation(conv)
        except Exception as e:
            logger.warning(f"Single conversation sync warning: {e}")

    execute("UPDATE chat_conversations SET unread_count = 0 WHERE id = %s", (conv_id,))

    msgs = query_all("""
        SELECT id, external_msg_id, direction, sender_name, message_text, media_url, media_type,
               COALESCE(reply_to_text, '') as reply_to_text,
               COALESCE(reactions_json, '{}') as reactions_json,
               sent_at
        FROM chat_messages
        WHERE conversation_id = %s
        ORDER BY sent_at ASC, id ASC
        LIMIT 200
    """, (conv_id,))

    def _parse_rx(raw):
        try:
            d = json.loads(raw or '{}')
            return d if isinstance(d, dict) else {}
        except Exception:
            return {}

    return jsonify({
        'success': True,
        'conversation': {
            'id': conv['id'],
            'platform': conv['platform'],
            'account_name': conv.get('account_name') or '',
            'participant_name': conv['participant_name'] or 'Customer',
            'participant_handle': conv.get('participant_handle') or '',
            'participant_phone': conv.get('participant_phone') or '',
            'participant_avatar': conv.get('participant_avatar') or '',
            'is_pinned': bool(conv.get('is_pinned') or False),
        },
        'messages': [
            {
                'id': m['id'],
                'direction': m['direction'],
                'sender_name': m.get('sender_name') or '',
                'text': m.get('message_text') or '',
                'media_url': m.get('media_url') or '',
                'media_type': m.get('media_type') or '',
                'reply_to_text': m.get('reply_to_text') or '',
                'reactions': _parse_rx(m.get('reactions_json')),
                'time': _fmt_time_short(m.get('sent_at')),
            }
            for m in msgs
        ]
    })


@chat_control_bp.route('/api/mobile/chat/conversations/<int:conv_id>/send', methods=['POST'])
@mobile_auth_required
def api_chat_send_message(conv_id):
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    text = (data.get('text') or '').strip()
    reply_to_text = (data.get('reply_to_text') or '').strip()[:240]
    media_b64 = (data.get('media_base64') or '').strip()
    media_ext = (data.get('media_ext') or 'jpg').strip().lower().lstrip('.')
    if media_ext not in ('jpg', 'jpeg', 'png', 'webp'):
        media_ext = 'jpg'

    if not text and not media_b64:
        return jsonify({'success': False, 'error': 'Message or image is required'}), 400

    conv = query_one("""
        SELECT c.*, a.account_type, a.credentials_json, a.external_account_id, a.display_name as account_name
        FROM chat_conversations c
        JOIN chat_accounts a ON c.account_id = a.id
        WHERE c.id = %s
    """, (conv_id,))
    if not conv:
        return jsonify({'success': False, 'error': 'Conversation not found'}), 404

    media_url = ''
    media_type = ''
    local_media_path = ''
    if media_b64:
        import base64
        if ',' in media_b64:
            media_b64 = media_b64.split(',', 1)[1]
        raw_bytes = base64.b64decode(media_b64)
        up_dir = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'static', 'uploads', 'chat')
        os.makedirs(up_dir, exist_ok=True)
        fname = f"chat_{conv_id}_{int(time.time() * 1000)}.{media_ext}"
        local_media_path = os.path.join(up_dir, fname)
        with open(local_media_path, 'wb') as f:
            f.write(raw_bytes)
        media_url = f"/static/uploads/chat/{fname}"
        media_type = 'photo'

    creds = json.loads(conv.get('credentials_json') or '{}')
    acct_type = conv['account_type']
    ext_msg_id = ''
    send_text = f"↩ {reply_to_text}\n{text}" if (reply_to_text and text) else text

    try:
        if acct_type == 'telegram_bot':
            bot_token = creds.get('bot_token') or ''
            if local_media_path:
                with open(local_media_path, 'rb') as fp:
                    resp = requests.post(
                        f"https://api.telegram.org/bot{bot_token}/sendPhoto",
                        data={'chat_id': conv['external_chat_id'], 'caption': send_text},
                        files={'photo': fp},
                        timeout=20
                    )
            else:
                resp = requests.post(
                    f"https://api.telegram.org/bot{bot_token}/sendMessage",
                    json={'chat_id': conv['external_chat_id'], 'text': send_text},
                    timeout=15
                )
            rj = resp.json()
            if not rj.get('ok'):
                return jsonify({'success': False, 'error': rj.get('description') or 'Telegram send failed'}), 400
            ext_msg_id = f"tg_{rj['result']['message_id']}"

        elif acct_type == 'telegram_user':
            ext_msg_id = _telethon_send_text(
                api_id=int(creds['api_id']),
                api_hash=creds['api_hash'],
                session_str=creds['session_string'],
                peer_id=int(conv['external_chat_id']),
                text=send_text or '[Photo]',
                file_path=local_media_path or None
            )

        elif acct_type == 'facebook_page':
            page_token = creds.get('page_access_token') or ''
            recipient_psid = conv.get('participant_id') or ''
            if not recipient_psid:
                return jsonify({'success': False, 'error': 'Missing Facebook recipient PSID for this thread'}), 400
            if media_url:
                pub_img = f"{_public_base_url()}{media_url}"
                requests.post(
                    "https://graph.facebook.com/v19.0/me/messages",
                    params={'access_token': page_token},
                    json={
                        'recipient': {'id': recipient_psid},
                        'messaging_type': 'RESPONSE',
                        'message': {'attachment': {'type': 'image', 'payload': {'url': pub_img, 'is_reusable': True}}}
                    },
                    timeout=15
                )
            if send_text:
                resp = requests.post(
                    "https://graph.facebook.com/v19.0/me/messages",
                    params={'access_token': page_token},
                    json={
                        'recipient': {'id': recipient_psid},
                        'messaging_type': 'RESPONSE',
                        'message': {'text': send_text}
                    },
                    timeout=15
                )
                rj = resp.json()
                if 'error' in rj:
                    err_msg = rj['error'].get('message') or 'Facebook Messenger send failed'
                    return jsonify({'success': False, 'error': err_msg}), 400
                ext_msg_id = rj.get('message_id') or f"fb_out_{int(time.time() * 1000)}"
            else:
                ext_msg_id = f"fb_img_{int(time.time() * 1000)}"
        else:
            return jsonify({'success': False, 'error': f'Unsupported account type: {acct_type}'}), 400

        now = datetime.now()
        _upsert_conversation_and_message(
            account_id=conv['account_id'],
            platform=conv['platform'],
            external_chat_id=conv['external_chat_id'],
            participant_name=conv['participant_name'],
            participant_id=conv.get('participant_id') or '',
            external_msg_id=ext_msg_id,
            direction='out',
            sender_name='You',
            message_text=text,
            media_url=media_url,
            media_type=media_type,
            sent_at=now,
            increment_unread=False
        )
        if reply_to_text and ext_msg_id:
            execute(
                "UPDATE chat_messages SET reply_to_text = %s WHERE conversation_id = %s AND external_msg_id = %s",
                (reply_to_text, conv_id, ext_msg_id)
            )
        return jsonify({
            'success': True,
            'message': {
                'direction': 'out',
                'sender_name': 'You',
                'text': text,
                'media_url': media_url,
                'media_type': media_type,
                'reply_to_text': reply_to_text,
                'reactions': {},
                'time': _fmt_time_short(now),
            }
        })
    except Exception as e:
        logger.error(f"Chat send error: {e}", exc_info=True)
        return jsonify({'success': False, 'error': str(e)}), 500


# ==============================================================================
# 2. TELEGRAM LOGIN FLOWS (PERSONAL ACCOUNT PHONE+OTP & BOT TOKEN)
# ==============================================================================

@chat_control_bp.route('/api/mobile/chat/connect/telegram-bot', methods=['POST'])
@mobile_auth_required
def api_connect_telegram_bot():
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    bot_token = (data.get('bot_token') or '').strip()
    if ':' not in bot_token:
        return jsonify({'success': False, 'error': 'Invalid Telegram Bot Token format'}), 400

    resp = requests.get(f"https://api.telegram.org/bot{bot_token}/getMe", timeout=12)
    rj = resp.json()
    if not rj.get('ok'):
        return jsonify({'success': False, 'error': rj.get('description') or 'Invalid Bot Token'}), 400

    bot_info = rj['result']
    bot_id = str(bot_info['id'])
    bot_name = bot_info.get('first_name') or 'Telegram Bot'
    bot_user = f"@{bot_info.get('username')}" if bot_info.get('username') else ''

    existing = query_one(
        "SELECT id FROM chat_accounts WHERE account_type = 'telegram_bot' AND external_account_id = %s",
        (bot_id,)
    )
    creds_str = json.dumps({'bot_token': bot_token})
    if existing:
        acc_id = existing['id']
        execute("""
            UPDATE chat_accounts
            SET display_name = %s, handle = %s, credentials_json = %s, is_active = TRUE, updated_at = CURRENT_TIMESTAMP
            WHERE id = %s
        """, (bot_name, bot_user, creds_str, acc_id))
    else:
        acc_id = execute_returning_id("""
            INSERT INTO chat_accounts (platform, account_type, external_account_id, display_name, handle, credentials_json)
            VALUES ('telegram', 'telegram_bot', %s, %s, %s, %s)
            RETURNING id
        """, (bot_id, bot_name, bot_user, creds_str))

    # Register live webhook on public HTTPS domain
    pub = _public_base_url()
    if pub.startswith('https://'):
        wh_url = f"{pub}/api/mobile/chat/webhook/telegram/{acc_id}"
        try:
            requests.post(
                f"https://api.telegram.org/bot{bot_token}/setWebhook",
                json={'url': wh_url},
                timeout=10
            )
        except Exception as e:
            logger.warning(f"Telegram setWebhook warning: {e}")

    return jsonify({
        'success': True,
        'account_id': acc_id,
        'message': f"Connected Telegram Bot {bot_name} ({bot_user})"
    })


@chat_control_bp.route('/api/mobile/chat/connect/telegram-phone/send-code', methods=['POST'])
@mobile_auth_required
def api_telegram_phone_send_code():
    """Step 1 of Personal Telegram Login: Send OTP code to phone number via Telethon."""
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    try:
        api_id = int(str(data.get('api_id') or '').strip())
    except Exception:
        return jsonify({'success': False, 'error': 'Enter a valid numeric Telegram API ID (from my.telegram.org)'}), 400
    api_hash = (data.get('api_hash') or '').strip()
    phone = (data.get('phone') or '').strip()
    if not api_hash or not phone:
        return jsonify({'success': False, 'error': 'API Hash and Phone number (e.g. +855...) are required'}), 400

    try:
        res = _run_async(_telethon_send_code_async(api_id, api_hash, phone))
        return jsonify({
            'success': True,
            'phone_code_hash': res['phone_code_hash'],
            'temp_session': res['temp_session'],
            'message': f"OTP code sent to {phone} on Telegram/SMS"
        })
    except Exception as e:
        logger.error(f"Telegram send_code error: {e}", exc_info=True)
        return jsonify({'success': False, 'error': str(e)}), 400


@chat_control_bp.route('/api/mobile/chat/connect/telegram-phone/verify-code', methods=['POST'])
@mobile_auth_required
def api_telegram_phone_verify_code():
    """Step 2 of Personal Telegram Login: Verify OTP (+ optional 2FA password) & sync chats."""
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    try:
        api_id = int(str(data.get('api_id') or '').strip())
    except Exception:
        return jsonify({'success': False, 'error': 'Invalid API ID'}), 400
    api_hash = (data.get('api_hash') or '').strip()
    phone = (data.get('phone') or '').strip()
    code = (data.get('code') or '').strip()
    phone_code_hash = (data.get('phone_code_hash') or '').strip()
    temp_session = (data.get('temp_session') or '').strip()
    password_2fa = (data.get('password') or '').strip()

    if not code or not phone_code_hash or not temp_session:
        return jsonify({'success': False, 'error': 'Verification code is required'}), 400

    try:
        info = _run_async(_telethon_verify_code_async(
            api_id=api_id,
            api_hash=api_hash,
            phone=phone,
            code=code,
            phone_code_hash=phone_code_hash,
            temp_session=temp_session,
            password_2fa=password_2fa
        ))
        uid = str(info['user_id'])
        disp = info['display_name']
        handle = info['handle']
        creds_str = json.dumps({
            'api_id': api_id,
            'api_hash': api_hash,
            'phone': phone,
            'session_string': info['session_string']
        })
        existing = query_one(
            "SELECT id FROM chat_accounts WHERE account_type = 'telegram_user' AND external_account_id = %s",
            (uid,)
        )
        if existing:
            acc_id = existing['id']
            execute("""
                UPDATE chat_accounts
                SET display_name = %s, handle = %s, credentials_json = %s, is_active = TRUE, updated_at = CURRENT_TIMESTAMP
                WHERE id = %s
            """, (disp, handle, creds_str, acc_id))
        else:
            acc_id = execute_returning_id("""
                INSERT INTO chat_accounts (platform, account_type, external_account_id, display_name, handle, credentials_json)
                VALUES ('telegram', 'telegram_user', %s, %s, %s, %s)
                RETURNING id
            """, (uid, disp, handle, creds_str))

        # Immediately sync recent private Telegram dialogs
        try:
            _sync_telegram_user_account(acc_id, json.loads(creds_str), limit_dialogs=25)
        except Exception as se:
            logger.warning(f"Initial Telegram sync warning: {se}")

        return jsonify({
            'success': True,
            'account_id': acc_id,
            'message': f"Signed in to Telegram as {disp}"
        })
    except Exception as e:
        logger.error(f"Telegram verify_code error: {e}", exc_info=True)
        return jsonify({'success': False, 'error': str(e)}), 400


# ==============================================================================
# 3. FACEBOOK PAGE INBOX CONNECT & SYNC (GRAPH API + WEBHOOK)
# ==============================================================================

@chat_control_bp.route('/api/mobile/chat/connect/facebook-page', methods=['POST'])
@mobile_auth_required
def api_connect_facebook_page():
    """Connect Facebook Page Inbox using a Page Access Token or User Access Token."""
    ensure_chat_schema()
    data = request.get_json(silent=True) or {}
    access_token = (data.get('access_token') or '').strip()
    if not access_token:
        return jsonify({'success': False, 'error': 'Facebook Page Access Token is required'}), 400

    try:
        # First check if this is a User token managing multiple Pages (/me/accounts)
        pages_added = []
        acc_resp = requests.get(
            "https://graph.facebook.com/v19.0/me/accounts",
            params={'access_token': access_token, 'fields': 'id,name,access_token,picture{url}'},
            timeout=15
        )
        acc_json = acc_resp.json()
        if isinstance(acc_json.get('data'), list) and len(acc_json['data']) > 0:
            for pg in acc_json['data']:
                pid = str(pg['id'])
                pname = pg.get('name') or f"FB Page {pid}"
                ptok = pg.get('access_token') or access_token
                pavatar = ((pg.get('picture') or {}).get('data') or {}).get('url') or ''
                acc_id = _save_fb_page_account(pid, pname, pavatar, ptok)
                pages_added.append((acc_id, pname, ptok))
        else:
            # Direct Page Access Token (/me)
            me_resp = requests.get(
                "https://graph.facebook.com/v19.0/me",
                params={'access_token': access_token, 'fields': 'id,name,picture{url}'},
                timeout=15
            )
            me_json = me_resp.json()
            if 'error' in me_json:
                return jsonify({'success': False, 'error': me_json['error'].get('message') or 'Invalid Facebook token'}), 400
            pid = str(me_json['id'])
            pname = me_json.get('name') or f"FB Page {pid}"
            pavatar = ((me_json.get('picture') or {}).get('data') or {}).get('url') or ''
            acc_id = _save_fb_page_account(pid, pname, pavatar, access_token)
            pages_added.append((acc_id, pname, access_token))

        # Subscribe Page to webhook & sync recent Page Inbox conversations
        for acc_id, pname, ptok in pages_added:
            try:
                requests.post(
                    "https://graph.facebook.com/v19.0/me/subscribed_apps",
                    params={'access_token': ptok, 'subscribed_fields': 'messages,messaging_postbacks'},
                    timeout=10
                )
            except Exception:
                pass
            try:
                _sync_facebook_page_account(acc_id, {'page_access_token': ptok}, limit_convs=25)
            except Exception as se:
                logger.warning(f"Initial FB sync warning for {pname}: {se}")

        names_str = ", ".join(n for _, n, _ in pages_added)
        return jsonify({
            'success': True,
            'message': f"Connected Facebook Page Inbox: {names_str}"
        })
    except Exception as e:
        logger.error(f"Facebook connect error: {e}", exc_info=True)
        return jsonify({'success': False, 'error': str(e)}), 400


def _save_fb_page_account(page_id, page_name, avatar_url, page_token):
    creds_str = json.dumps({'page_id': page_id, 'page_access_token': page_token})
    existing = query_one(
        "SELECT id FROM chat_accounts WHERE account_type = 'facebook_page' AND external_account_id = %s",
        (page_id,)
    )
    if existing:
        acc_id = existing['id']
        execute("""
            UPDATE chat_accounts
            SET display_name = %s, avatar_url = %s, credentials_json = %s, is_active = TRUE, updated_at = CURRENT_TIMESTAMP
            WHERE id = %s
        """, (page_name, avatar_url, creds_str, acc_id))
        return acc_id
    return execute_returning_id("""
        INSERT INTO chat_accounts (platform, account_type, external_account_id, display_name, handle, avatar_url, credentials_json)
        VALUES ('facebook', 'facebook_page', %s, %s, 'Facebook Page', %s, %s)
        RETURNING id
    """, (page_id, page_name, avatar_url, creds_str))


# ==============================================================================
# 4. REAL-TIME PUBLIC WEBHOOKS (TELEGRAM BOT + FACEBOOK MESSENGER)
# ==============================================================================

@chat_control_bp.route('/api/mobile/chat/webhook/telegram/<int:acc_id>', methods=['POST'])
def webhook_telegram_bot(acc_id):
    ensure_chat_schema()
    acc = query_one("SELECT * FROM chat_accounts WHERE id = %s AND is_active = TRUE", (acc_id,))
    if not acc:
        return jsonify({'ok': True})

    upd = request.get_json(silent=True) or {}
    msg = upd.get('message') or upd.get('edited_message')
    if not msg:
        return jsonify({'ok': True})

    chat = msg.get('chat') or {}
    chat_id = str(chat.get('id') or '')
    if not chat_id:
        return jsonify({'ok': True})

    sender = msg.get('from') or {}
    first = (sender.get('first_name') or '').strip()
    last = (sender.get('last_name') or '').strip()
    full_name = f"{first} {last}".strip() or chat.get('title') or 'Telegram User'
    username = f"@{sender.get('username')}" if sender.get('username') else ''
    text = msg.get('text') or msg.get('caption') or ''
    media_type = 'photo' if msg.get('photo') else ('document' if msg.get('document') else '')
    ts = datetime.fromtimestamp(msg.get('date', time.time()), tz=timezone.utc).replace(tzinfo=None)

    _upsert_conversation_and_message(
        account_id=acc_id,
        platform='telegram',
        external_chat_id=chat_id,
        participant_name=full_name,
        participant_id=str(sender.get('id') or chat_id),
        participant_handle=username,
        external_msg_id=f"tg_{msg.get('message_id')}",
        direction='in',
        sender_name=full_name,
        message_text=text,
        media_type=media_type,
        sent_at=ts,
        increment_unread=True
    )
    return jsonify({'ok': True})


@chat_control_bp.route('/api/mobile/chat/webhook/facebook', methods=['GET', 'POST'])
def webhook_facebook_messenger():
    ensure_chat_schema()
    if request.method == 'GET':
        mode = request.args.get('hub.mode')
        token = request.args.get('hub.verify_token')
        challenge = request.args.get('hub.challenge') or ''
        if mode == 'subscribe' and token == _fb_verify_token():
            return challenge, 200
        return 'Forbidden', 403

    payload = request.get_json(silent=True) or {}
    for entry in payload.get('entry') or []:
        page_id = str(entry.get('id') or '')
        acc = query_one(
            "SELECT * FROM chat_accounts WHERE account_type = 'facebook_page' AND external_account_id = %s AND is_active = TRUE",
            (page_id,)
        )
        if not acc:
            continue
        creds = json.loads(acc.get('credentials_json') or '{}')
        page_token = creds.get('page_access_token') or ''

        for ev in entry.get('messaging') or []:
            msg = ev.get('message')
            if not msg:
                continue
            is_echo = bool(msg.get('is_echo'))
            sender_id = str((ev.get('sender') or {}).get('id') or '')
            recipient_id = str((ev.get('recipient') or {}).get('id') or '')
            customer_psid = recipient_id if is_echo else sender_id
            if not customer_psid:
                continue

            cust_name = 'Facebook User'
            cust_avatar = ''
            if page_token and not is_echo:
                try:
                    pr = requests.get(
                        f"https://graph.facebook.com/v19.0/{customer_psid}",
                        params={'access_token': page_token, 'fields': 'first_name,last_name,profile_pic'},
                        timeout=6
                    ).json()
                    fn = f"{pr.get('first_name') or ''} {pr.get('last_name') or ''}".strip()
                    if fn:
                        cust_name = fn
                    cust_avatar = pr.get('profile_pic') or ''
                except Exception:
                    pass

            text = msg.get('text') or ''
            atts = msg.get('attachments') or []
            media_url = ''
            media_type = ''
            if atts:
                media_type = atts[0].get('type') or 'attachment'
                media_url = ((atts[0].get('payload') or {}).get('url')) or ''

            ts_ms = ev.get('timestamp') or int(time.time() * 1000)
            sent_dt = datetime.fromtimestamp(ts_ms / 1000.0, tz=timezone.utc).replace(tzinfo=None)

            _upsert_conversation_and_message(
                account_id=acc['id'],
                platform='facebook',
                external_chat_id=customer_psid,
                participant_name=cust_name,
                participant_id=customer_psid,
                participant_handle=acc['display_name'],
                participant_avatar=cust_avatar,
                external_msg_id=msg.get('mid') or f"fb_{ts_ms}",
                direction='out' if is_echo else 'in',
                sender_name='You' if is_echo else cust_name,
                message_text=text,
                media_url=media_url,
                media_type=media_type,
                sent_at=sent_dt,
                increment_unread=(not is_echo)
            )
    return 'EVENT_RECEIVED', 200


# ==============================================================================
# 5. SYNC HELPERS (TELETHON + FACEBOOK GRAPH CONVERSATIONS)
# ==============================================================================

def _run_async(coro):
    loop = asyncio.new_event_loop()
    try:
        return loop.run_until_complete(coro)
    finally:
        loop.close()


async def _telethon_send_code_async(api_id, api_hash, phone):
    from telethon import TelegramClient
    from telethon.sessions import StringSession
    client = TelegramClient(StringSession(), api_id, api_hash)
    await client.connect()
    try:
        sent = await client.send_code_request(phone)
        return {
            'phone_code_hash': sent.phone_code_hash,
            'temp_session': client.session.save()
        }
    finally:
        await client.disconnect()


async def _telethon_verify_code_async(api_id, api_hash, phone, code, phone_code_hash, temp_session, password_2fa=''):
    from telethon import TelegramClient
    from telethon.errors import SessionPasswordNeededError
    from telethon.sessions import StringSession
    client = TelegramClient(StringSession(temp_session), api_id, api_hash)
    await client.connect()
    try:
        try:
            user = await client.sign_in(phone=phone, code=code, phone_code_hash=phone_code_hash)
        except SessionPasswordNeededError:
            if not password_2fa:
                raise ValueError('Two-Step Verification (2FA) password is enabled on this Telegram account — please enter your 2FA password.')
            user = await client.sign_in(password=password_2fa)
        fn = f"{getattr(user, 'first_name', '') or ''} {getattr(user, 'last_name', '') or ''}".strip() or phone
        uname = f"@{user.username}" if getattr(user, 'username', None) else phone
        return {
            'user_id': user.id,
            'display_name': fn,
            'handle': uname,
            'session_string': client.session.save()
        }
    finally:
        await client.disconnect()


def _telethon_send_text(api_id, api_hash, session_str, peer_id, text, file_path=None):
    async def _do():
        from telethon import TelegramClient
        from telethon.sessions import StringSession
        client = TelegramClient(StringSession(session_str), api_id, api_hash)
        await client.connect()
        try:
            if file_path:
                msg = await client.send_file(peer_id, file_path, caption=text if text != '[Photo]' else '')
            else:
                msg = await client.send_message(peer_id, text)
            return f"tg_{msg.id}"
        finally:
            await client.disconnect()
    return _run_async(_do())


def _sync_telegram_user_account(acc_id, creds, limit_dialogs=20):
    api_id = int(creds['api_id'])
    api_hash = creds['api_hash']
    session_str = creds['session_string']

    async def _pull():
        from telethon import TelegramClient
        from telethon.sessions import StringSession
        client = TelegramClient(StringSession(session_str), api_id, api_hash)
        await client.connect()
        out = []
        try:
            dialogs = await client.get_dialogs(limit=limit_dialogs)
            for d in dialogs:
                if not (d.is_user or d.is_group):
                    continue
                ent = d.entity
                if getattr(ent, 'bot', False):
                    continue
                chat_id = d.id
                name = d.name or 'Telegram Chat'
                uname = f"@{getattr(ent, 'username', '')}" if getattr(ent, 'username', None) else ''
                phone = f"+{ent.phone}" if getattr(ent, 'phone', None) else ''
                msgs = await client.get_messages(ent, limit=12)
                msg_list = []
                for m in reversed(msgs):
                    txt = m.message or ''
                    mtype = 'media' if (m.media and not txt) else ''
                    if not txt and not mtype:
                        continue
                    msg_list.append({
                        'id': f"tg_{m.id}",
                        'out': bool(m.out),
                        'text': txt,
                        'media_type': mtype,
                        'date': m.date.astimezone(timezone.utc).replace(tzinfo=None) if m.date else datetime.now()
                    })
                out.append({
                    'chat_id': str(chat_id),
                    'name': name,
                    'handle': uname,
                    'phone': phone,
                    'unread': int(d.unread_count or 0),
                    'messages': msg_list
                })
        finally:
            await client.disconnect()
        return out

    dialogs_data = _run_async(_pull())
    for d in dialogs_data:
        for m in d['messages']:
            _upsert_conversation_and_message(
                account_id=acc_id,
                platform='telegram',
                external_chat_id=d['chat_id'],
                participant_name=d['name'],
                participant_id=d['chat_id'],
                participant_handle=d['handle'],
                participant_phone=d['phone'],
                external_msg_id=m['id'],
                direction='out' if m['out'] else 'in',
                sender_name='You' if m['out'] else d['name'],
                message_text=m['text'],
                media_type=m['media_type'],
                sent_at=m['date'],
                increment_unread=False
            )
        execute(
            "UPDATE chat_conversations SET unread_count = %s WHERE account_id = %s AND external_chat_id = %s",
            (d['unread'], acc_id, d['chat_id'])
        )
    execute("UPDATE chat_accounts SET last_synced_at = CURRENT_TIMESTAMP WHERE id = %s", (acc_id,))


def _sync_facebook_page_account(acc_id, creds, limit_convs=20):
    page_token = creds.get('page_access_token') or ''
    if not page_token:
        return
    acc = query_one("SELECT external_account_id, display_name FROM chat_accounts WHERE id = %s", (acc_id,))
    page_id = str((acc or {}).get('external_account_id') or creds.get('page_id') or '')
    page_name = (acc or {}).get('display_name') or 'Facebook Page'

    resp = requests.get(
        "https://graph.facebook.com/v19.0/me/conversations",
        params={
            'access_token': page_token,
            'limit': limit_convs,
            'fields': 'id,updated_time,unread_count,participants,messages.limit(15){id,message,from,created_time,attachments}'
        },
        timeout=15
    )
    rj = resp.json()
    for conv in rj.get('data') or []:
        participants = (conv.get('participants') or {}).get('data') or []
        cust = next((p for p in participants if str(p.get('id')) != page_id), participants[0] if participants else {})
        psid = str(cust.get('id') or conv.get('id') or '')
        cname = cust.get('name') or 'Facebook Customer'
        unread = int(conv.get('unread_count') or 0)

        raw_msgs = ((conv.get('messages') or {}).get('data') or [])
        for m in reversed(raw_msgs):
            sender = m.get('from') or {}
            is_out = str(sender.get('id') or '') == page_id
            txt = m.get('message') or ''
            atts = ((m.get('attachments') or {}).get('data') or [])
            mtype = (atts[0].get('mime_type') or 'attachment') if atts else ''
            murl = ((atts[0].get('image_data') or {}).get('url') or '') if atts else ''
            dt_str = m.get('created_time') or conv.get('updated_time') or ''
            try:
                dt = datetime.strptime(dt_str, '%Y-%m-%dT%H:%M:%S%z').astimezone(timezone.utc).replace(tzinfo=None)
            except Exception:
                dt = datetime.now()

            _upsert_conversation_and_message(
                account_id=acc_id,
                platform='facebook',
                external_chat_id=psid,
                participant_name=cname,
                participant_id=psid,
                participant_handle=page_name,
                external_msg_id=m.get('id') or '',
                direction='out' if is_out else 'in',
                sender_name='You' if is_out else (sender.get('name') or cname),
                message_text=txt,
                media_url=murl,
                media_type=mtype,
                sent_at=dt,
                increment_unread=False
            )
        execute(
            "UPDATE chat_conversations SET unread_count = %s WHERE account_id = %s AND external_chat_id = %s",
            (unread, acc_id, psid)
        )
    execute("UPDATE chat_accounts SET last_synced_at = CURRENT_TIMESTAMP WHERE id = %s", (acc_id,))


def _sync_single_conversation(conv):
    creds = json.loads(conv.get('credentials_json') or '{}')
    atype = conv.get('account_type')
    if atype == 'telegram_user':
        _sync_telegram_user_account(conv['account_id'], creds, limit_dialogs=15)
    elif atype == 'facebook_page':
        _sync_facebook_page_account(conv['account_id'], creds, limit_convs=15)


def _sync_all_active_accounts(limit_per_account=15):
    accounts = query_all("SELECT id, account_type, credentials_json FROM chat_accounts WHERE is_active = TRUE")
    for a in accounts:
        creds = json.loads(a.get('credentials_json') or '{}')
        try:
            if a['account_type'] == 'telegram_user':
                _sync_telegram_user_account(a['id'], creds, limit_dialogs=limit_per_account)
            elif a['account_type'] == 'facebook_page':
                _sync_facebook_page_account(a['id'], creds, limit_convs=limit_per_account)
        except Exception as e:
            logger.warning(f"Account sync error ({a['id']}): {e}")
