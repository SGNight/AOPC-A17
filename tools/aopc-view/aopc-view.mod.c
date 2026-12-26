#include <linux/module.h>
#include <linux/export-internal.h>
#include <linux/compiler.h>

MODULE_INFO(name, KBUILD_MODNAME);

__visible struct module __this_module
__section(".gnu.linkonce.this_module") = {
	.name = KBUILD_MODNAME,
	.init = init_module,
#ifdef CONFIG_MODULE_UNLOAD
	.exit = cleanup_module,
#endif
	.arch = MODULE_ARCH_INIT,
};



static const struct modversion_info ____versions[]
__used __section("__versions") = {
	{ 0x7aa1756e, "kvfree" },
	{ 0x037a0cba, "kfree" },
	{ 0xf0fdf6cb, "__stack_chk_fail" },
	{ 0x51c170f8, "seq_release" },
	{ 0x656e4a6e, "snprintf" },
	{ 0x792b67cd, "__kvmalloc_node_noprof" },
	{ 0xe285a890, "kvrealloc_node_align_noprof" },
	{ 0x69acdf38, "memcpy" },
	{ 0xe2d5255a, "strcmp" },
	{ 0x83d7252f, "filp_open" },
	{ 0x8c9da02e, "kernel_read" },
	{ 0x20de9ae1, "filp_close" },
	{ 0x01d240c3, "__seq_puts" },
	{ 0xbc8f0d0b, "seq_putc" },
	{ 0xa9706355, "single_open" },
	{ 0x52e314f4, "seq_printf" },
	{ 0xfab26d29, "copy_from_user_nofault" },
	{ 0x754d539c, "strlen" },
	{ 0x349cba85, "strchr" },
	{ 0x263c3152, "bcmp" },
	{ 0x1e6d26a8, "strstr" },
	{ 0xcf7f706d, "__tracepoint_mmap_lock_start_locking" },
	{ 0x9b82e1c8, "down_read_trylock" },
	{ 0xa9dd352e, "__tracepoint_mmap_lock_acquire_returned" },
	{ 0x9740d5a2, "find_vma" },
	{ 0x3890a4d6, "__tracepoint_mmap_lock_released" },
	{ 0x84542577, "up_read" },
	{ 0xef7e5489, "__mmap_lock_do_trace_start_locking" },
	{ 0xd1110231, "__mmap_lock_do_trace_acquire_returned" },
	{ 0xeef1ba56, "__mmap_lock_do_trace_released" },
	{ 0x2661d0b6, "__kmalloc_noprof" },
	{ 0x11089ac7, "_ctype" },
	{ 0xa07a37f0, "memchr" },
	{ 0xb0e602eb, "memmove" },
	{ 0xd2604887, "copy_to_user_nofault" },
	{ 0x6d56d8f5, "param_ops_int" },
	{ 0x926fe23c, "param_ops_charp" },
	{ 0x8faae260, "seq_read" },
	{ 0x428193f0, "seq_lseek" },
	{ 0x4ab63a81, "single_release" },
	{ 0x8bc081e4, "proc_mkdir_mode" },
	{ 0xd4e756a5, "proc_create" },
	{ 0x92997ed8, "_printk" },
	{ 0x5b8239ca, "__x86_return_thunk" },
	{ 0x28460265, "register_kprobe" },
	{ 0x8b1d46c4, "register_kretprobe" },
	{ 0xe043af76, "unregister_kprobe" },
	{ 0x7bc091e4, "unregister_kretprobe" },
	{ 0xa5a05c56, "proc_remove" },
	{ 0xdc50aae2, "__ref_stack_chk_guard" },
	{ 0xc9225593, "current_task" },
	{ 0xfb578fc5, "memset" },
	{ 0x8b618d08, "overflowuid" },
	{ 0xc67e1059, "_raw_spin_lock_irqsave" },
	{ 0x52e94aa9, "_raw_spin_unlock_irqrestore" },
	{ 0x476b165a, "sized_strscpy" },
	{ 0x177c7a3c, "kmalloc_caches" },
	{ 0x3df812b5, "__kmalloc_cache_noprof" },
	{ 0x52adfc53, "seq_open" },
	{ 0xace4bbdb, "module_layout" },
};

MODULE_INFO(depends, "");

