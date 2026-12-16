// 加油台账的共用预设：记账页与「设置默认值」弹窗共用同一份，增删只改这里，两边自动跟着变。
import brandSinopec from '../assets/brand_sinopec.png';
import brandPetroChina from '../assets/brand_petrochina.png';

// 加油站 6 个
export const STATIONS = [
  { name: '中国石化', icon: brandSinopec },
  { name: '中国石油', icon: brandPetroChina },
  { name: '中国海油' },
  { name: '壳牌/外资' },
  { name: '民营油站' },
  { name: '其他加油站' }
];

// 油品 4 种
export const FUEL_TYPES = ['92#', '95#', '98#', '0# 柴油'];

// 常用 8 个备注标签（一行 4 个，两行排满）
export const NOTE_COMMON = ['日常通勤', '高速长途', '免费洗车', '加玻璃水', '周末特惠', '油价上涨前', '跳枪加满', '借车还车'];

// 记账页与设置弹窗直接摆出来的常用标签：12 个（一行 4 个，三行排满）
export const NOTE_QUICK = [...NOTE_COMMON, '自驾出游', '节假日自驾', '会员折扣', '银行立减'];

// 全屏标签库：4 组共 32 个
export const NOTE_CATEGORIES = [
  { title: '🚗 出行场景', tags: ['日常通勤', '高速长途', '自驾出游', '节假日自驾', '早晚高峰', '满载出行', '接送孩子', '夜间出行'] },
  { title: '🏷️ 优惠立减', tags: ['周末特惠', '会员折扣', '银行立减', '直降优惠', '积分抵扣', '油卡充值', '支付立减', '会员日'] },
  { title: '🧰 便民养护', tags: ['免费洗车', '加玻璃水', '抽奖赠品', '加油宝', '检查胎压', '顺道加油', '免费充气', '便利店购物'] },
  { title: '⛽ 加油时机', tags: ['油价上涨前', '跳枪加满', '亮灯补油', '临时补油', '节前加满', '借车还车', '油价下调前', '长途前加满'] }
];

// ---- 默认值读写（localStorage） ----
export const DEFAULT_KEYS = {
  discount: 'fuel_discount_default',
  station: 'fuel_default_station',
  amount: 'fuel_default_amount',
  notes: 'fuel_default_notes',
  price_mode: 'fuel_default_price_mode',
  price_manual: 'fuel_default_price_manual'
};

export function readDefaultDiscount() {
  try { return localStorage.getItem(DEFAULT_KEYS.discount) === 'discount' ? 'discount' : 'coupon'; } catch (e) { return 'coupon'; }
}

// 油价默认值来源：calendar=跟台账日历走（全国实时油价），manual=车主自己定一个固定单价（私人加油站等）
export function readDefaultPriceMode() {
  try { return localStorage.getItem(DEFAULT_KEYS.price_mode) === 'manual' ? 'manual' : 'calendar'; } catch (e) { return 'calendar'; }
}

export function readDefaultManualPrice() {
  try {
    const n = Number(localStorage.getItem(DEFAULT_KEYS.price_manual) || 0);
    return n > 0 ? n : 0;
  } catch (e) { return 0; }
}

export function readDefaultStation() {
  try { return localStorage.getItem(DEFAULT_KEYS.station) || ''; } catch (e) { return ''; }
}

export function readDefaultAmount() {
  try {
    const n = Number(localStorage.getItem(DEFAULT_KEYS.amount) || 0);
    return n > 0 ? n : 0;
  } catch (e) { return 0; }
}

export function readDefaultNotes() {
  try {
    const a = JSON.parse(localStorage.getItem(DEFAULT_KEYS.notes) || '[]');
    return Array.isArray(a) ? a.filter(t => typeof t === 'string' && t) : [];
  } catch (e) { return []; }
}
