# qBittorrent 偏好映射

[扩展的 BiglyBT 设置](biglybt-settings-coverage.md) · [API 覆盖](webapi-coverage.md)

以隔离宿主返回的 `app/preferences.biglybt_editable` 为准。后端识别字段不等于所有枚举、协议和运行环境均可用。API Key 通过单独操作管理，界面显示偏好还使用 `clientdata`。密码只写。高级页精简不影响其他选项卡中未适配控件的可见性。

高级页保留 10 项，分别是网络接口、绑定地址、重新检查确认、完成后重检、实例名称、刷新间隔、解析 Peer 主机名与国家、移除全部标签确认、从全部任务移除 Tracker 确认。构建时的原版资源重新导入流程会重放这项修改。

## 可提交给 setPreferences 的字段（136）

- `add_stopped_enabled`、`add_to_top_of_queue`、`add_trackers`、`add_trackers_enabled`、`add_trackers_from_url_enabled`
- `add_trackers_url`、`alt_dl_limit`、`alt_up_limit`、`alternative_webui_enabled`、`alternative_webui_path`
- `app_instance_name`、`auto_delete_mode`、`auto_tmm_enabled`、`banned_IPs`、`bypass_auth_subnet_whitelist`
- `bypass_auth_subnet_whitelist_enabled`、`bypass_local_auth`、`category_changed_tmm_enabled`、`confirm_remove_all_tags`、`confirm_remove_tracker_from_all_torrents`
- `confirm_torrent_deletion`、`confirm_torrent_recheck`、`current_interface_address`、`current_network_interface`、`delete_torrent_content_files`
- `dht`、`dl_limit`、`encryption`、`excluded_file_names`、`excluded_file_names_enabled`
- `file_log_age`、`file_log_age_type`、`file_log_backup_enabled`、`file_log_delete_old`、`file_log_enabled`
- `file_log_max_size`、`file_log_path`、`incomplete_files_ext`、`ip_filter_enabled`、`ip_filter_path`
- `limit_lan_peers`、`limit_tcp_overhead`、`listen_port`、`locale`、`lsd`
- `mail_notification_auth_enabled`、`mail_notification_email`、`mail_notification_enabled`、`mail_notification_encryption_type`、`mail_notification_password`
- `mail_notification_sender`、`mail_notification_smtp`、`mail_notification_username`、`max_active_checking_torrents`、`max_active_downloads`
- `max_active_torrents`、`max_active_uploads`、`max_connec`、`max_connec_per_torrent`、`max_inactive_seeding_time`
- `max_inactive_seeding_time_enabled`、`max_ratio`、`max_ratio_act`、`max_ratio_enabled`、`max_seeding_time`
- `max_seeding_time_enabled`、`max_uploads_per_torrent`、`merge_trackers`、`pex`、`preallocate_all`
- `proxy_auth_enabled`、`proxy_bittorrent`、`proxy_hostname_lookup`、`proxy_ip`、`proxy_password`
- `proxy_peer_connections`、`proxy_port`、`proxy_type`、`proxy_username`、`queueing_enabled`
- `recheck_completed_torrents`、`refresh_interval`、`remove_torrent_file_backup`、`resolve_peer_countries`、`resolve_peer_host_names`
- `rss_auto_downloading_enabled`、`rss_download_repack_proper_episodes`、`rss_fetch_delay`、`rss_max_articles_per_feed`、`rss_processing_enabled`
- `rss_refresh_interval`、`rss_smart_episode_filters`、`save_path`、`save_path_changed_tmm_enabled`、`scan_dirs`
- `schedule_from_hour`、`schedule_from_min`、`schedule_to_hour`、`schedule_to_min`、`scheduler_days`
- `scheduler_enabled`、`share_limits_mode`、`store_search_job_results`、`store_search_jobs`、`temp_path`
- `temp_path_enabled`、`torrent_changed_tmm_enabled`、`torrent_content_layout`、`torrent_files_backup_dir`、`torrent_files_backup_enabled`
- `torrent_files_finished_backup_dir`、`torrent_files_finished_backup_dir_enabled`、`torrent_stop_condition`、`up_limit`、`upnp`
- `use_category_paths_in_manual_mode`、`use_https`、`web_ui_address`、`web_ui_ban_duration`、`web_ui_clickjacking_protection_enabled`
- `web_ui_csrf_protection_enabled`、`web_ui_custom_http_headers`、`web_ui_domain_list`、`web_ui_host_header_validation_enabled`、`web_ui_https_cert_path`
- `web_ui_https_key_path`、`web_ui_max_auth_fail_count`、`web_ui_password`、`web_ui_port`、`web_ui_reverse_proxies_list`
- `web_ui_reverse_proxy_enabled`、`web_ui_secure_cookie_enabled`、`web_ui_session_timeout`、`web_ui_sessions_count_limit`、`web_ui_use_custom_http_headers_enabled`
- `web_ui_username`

## 高级页之前未通过通用偏好写入的字段（40）

- `performance_warning`、`status_bar_external_ip`、`use_unwanted_folder`、`autorun_on_torrent_added_enabled`、`autorun_on_torrent_added_program`
- `autorun_enabled`、`autorun_program`、`ssl_enabled`、`ssl_listen_port`、`random_port`
- `max_uploads`、`i2p_enabled`、`i2p_address`、`i2p_port`、`i2p_mixed_mode`
- `i2p_pex_enabled`、`i2p_inbound_quantity`、`i2p_outbound_quantity`、`i2p_inbound_length`、`i2p_outbound_length`
- `i2p_inbound_length_variance`、`i2p_outbound_length_variance`、`proxy_rss`、`proxy_misc`、`ip_filter_trackers`
- `bittorrent_protocol`、`limit_utp_rate`、`anonymous_mode`、`dont_count_slow_torrents`、`slow_torrent_dl_rate_threshold`
- `slow_torrent_ul_rate_threshold`、`slow_torrent_inactive_timer`、`add_trackers_url_list`、`web_ui_upnp`、`web_ui_api_key`
- `dyndns_enabled`、`dyndns_service`、`dyndns_username`、`dyndns_password`、`dyndns_domain`
