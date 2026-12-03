export const CATEGORY_OPTIONS = [
  { key: 'outerwear', label: '外套', barColor: '#111111' },
  { key: 'top', label: '上衣', barColor: '#374151' },
  { key: 'dress', label: '连衣裙', barColor: '#57534E' },
  { key: 'bottom', label: '下装', barColor: '#78716C' },
  { key: 'shoes', label: '鞋履', barColor: '#A3A3A3' },
  { key: 'bag', label: '包袋', barColor: '#BFBFBF' },
  { key: 'accessory', label: '配饰', barColor: '#DCDCDC' },
];

export const SUB_CATEGORY_PRESETS: Record<string, string[]> = {
  outerwear: ['西装外套', '短款开衫', '风衣', '毛呢大衣', '夹克', '针织开衫'],
  top: ['针织打底', '衬衫', 'T恤', '一字肩上衣', '吊带/背心', '卫衣'],
  dress: ['吊带连衣裙', '针织连衣裙', '收腰连衣裙', 'A字连衣裙', 'JSK背带裙'],
  bottom: ['半身短裙', '百褶短裙', '半身长裙', '直筒牛仔裤', '阔腿长裤', '短裤'],
  shoes: ['高跟鞋', '过膝长靴', '短靴', '乐福鞋', '玛丽珍鞋', '德训/板鞋', '凉鞋'],
  bag: ['腋下包', '链条包', '托特大包', '斜挎小包', '手提包'],
  accessory: [
    '丝袜/过膝袜',
    '耳环/耳饰',
    '发饰/发夹',
    '项链/颈饰',
    '手链/手镯',
    '戒指',
    '帽子',
    '围巾/丝巾',
    '眼镜/墨镜',
    '腰带',
    '胸针/挂饰',
    '其他配饰',
  ],
};

export function resolveItemSubType(
  category: string,
  name?: string,
  subCategory?: string
): string | null {
  const cat = (category || '').trim().toLowerCase();
  const hay = `${name || ''} ${subCategory || ''}`.toLowerCase();
  if (cat === 'accessory') {
    if (/丝袜|黑丝|白丝|过膝袜|长筒袜|连裤袜|打底袜|渔网|吊带袜|堆堆袜|中筒袜|袜/.test(hay)) {
      return 'hosiery';
    }
    if (/耳环|耳钉|耳饰|耳夹|耳坠/.test(hay)) return 'earring';
    if (/发夹|发卡|发饰|发箍|发圈|发带|头饰|抓夹|鲨鱼夹|蝴蝶结发/.test(hay)) return 'hair';
    if (/项链|颈链|锁骨链|吊坠|choker/.test(hay)) return 'necklace';
    if (/手链|手镯|手串|腕表|手表/.test(hay)) return 'bracelet';
    if (/戒指|指环/.test(hay)) return 'ring';
    if (/帽/.test(hay)) return 'hat';
    if (/围巾|丝巾|披肩/.test(hay)) return 'scarf';
    if (/墨镜|太阳镜|眼镜/.test(hay)) return 'eyewear';
    if (/腰带|皮带/.test(hay)) return 'belt';
    if (/胸针|别针|挂饰/.test(hay)) return 'brooch';
    return null;
  }
  if (cat === 'bottom') {
    if (/裙/.test(hay)) return 'skirt';
    if (/短裤|热裤|五分裤/.test(hay)) return 'shorts';
    if (/裤/.test(hay)) return 'pants';
    return null;
  }
  if (cat === 'shoes') {
    if (/高跟|细跟|猫跟|粗跟高跟/.test(hay)) return 'heels';
    if (/靴/.test(hay)) return 'boots';
    if (/运动|德训|板鞋|帆布|老爹鞋|球鞋/.test(hay)) return 'sneakers';
    if (/凉鞋|拖鞋/.test(hay)) return 'sandals';
    if (/乐福|玛丽珍|单鞋|平底|芭蕾/.test(hay)) return 'flats';
    return null;
  }
  return null;
}

export function inferSlotLabel(category: string, subCategory?: string): string {
  const sub = (subCategory || '').trim();
  if (category === 'accessory' && sub) {
    if (/丝袜|过膝袜|袜/.test(sub)) return '袜饰';
    return sub.split('/')[0];
  }
  if (category === 'bag' && sub) {
    return sub.split('/')[0];
  }
  return categoryLabel(category);
}

export function resolveWardrobeSubGroup(item: {
  category: string;
  subCategory?: string;
  name: string;
}): string | null {
  const hay = `${item.name || ''} ${item.subCategory || ''}`.toLowerCase();
  if (item.category === 'accessory') {
    if (/丝袜|过膝袜|渔网|吊带袜|堆堆袜|袜/.test(hay)) return '丝袜与袜饰';
    if (/耳环|耳钉|耳饰|耳夹|耳坠/.test(hay)) return '耳环与耳饰';
    if (/发夹|发卡|发饰|发箍|发圈|发带|头饰|抓夹|鲨鱼夹/.test(hay)) return '发饰与发夹';
    if (/项链|颈链|锁骨链|手镯|手链|手串|戒指|胸针|珠宝/.test(hay)) return '项链与手饰';
    if (/帽|围巾|丝巾|披肩|墨镜|太阳镜|眼镜|腰带|皮带|腕表|手表/.test(hay)) return '帽围与眼镜';
    return '其他配饰';
  }
  if (item.category === 'bag') {
    if (/托特|大容量|通勤大包/.test(hay)) return '托特大包';
    if (/链条|腋下|马鞍|单肩|新月|流浪/.test(hay)) return '链条与腋下包';
    if (/手提|斜挎|水桶|玩偶|双肩|包袋|背包/.test(hay)) return '手提与斜挎包';
    return '其他包袋';
  }
  if (item.category === 'bottom') {
    return /裙/.test(hay) ? '半身裙' : '裤装';
  }
  return null;
}

export const SEASON_OPTIONS = ['春', '夏', '秋', '冬'];

export const COLOR_SWATCHES = [
  { name: '米白', hex: '#F3EDE2', light: true },
  { name: '纯白', hex: '#FFFFFF', light: true },
  { name: '燕麦', hex: '#DFD3C3', light: true },
  { name: '卡其', hex: '#C7B299', light: true },
  { name: '焦糖棕', hex: '#8A5230', light: false },
  { name: '牛仔蓝', hex: '#3B5372', light: false },
  { name: '雾霾蓝', hex: '#6F869C', light: false },
  { name: '炭黑', hex: '#262628', light: false },
  { name: '薄荷绿', hex: '#7FD8BE', light: true },
  { name: '橄榄绿', hex: '#6E7F52', light: false },
  { name: '淡粉', hex: '#F4C2CE', light: true },
  { name: '酒红', hex: '#5E182E', light: false },
  { name: '浅灰', hex: '#B8BCC2', light: true },
  { name: '浅黄', hex: '#F2DF9B', light: true },
  { name: '浅紫', hex: '#C8B8E0', light: true },
  { name: '银色', hex: '#D4D7DC', light: true },
];

export const ALL_STYLE_OPTIONS = [
  '极简通勤',
  '温柔韩系',
  '美拉德复古',
  'Clean Fit',
  '学院风',
  '法式松弛',
];

export const DISLIKED_COLOR_OPTIONS = ['荧光绿', '亮芭比粉', '电光紫', '高饱和橙'];

export const CITY_OPTIONS = [
  '武汉', '北京', '上海', '杭州', '成都', '广州', '深圳',
  '南京', '西安', '重庆', '长沙', '苏州', '厦门', '青岛', '哈尔滨', '三亚',
];

export const WEATHER_PRESETS = [
  { id: 'cool', label: '微凉多云', condition: '多云', temp: 18, icon: 'cloud-sun', tip: '适宜叠穿', seasonHint: '秋' },
  { id: 'warm', label: '晴暖初夏', condition: '晴朗', temp: 26, icon: 'sun', tip: '轻薄透气', seasonHint: '夏' },
  { id: 'cold', label: '降温小雨', condition: '小雨', temp: 9, icon: 'cloud-rain', tip: '保暖防风', seasonHint: '冬' },
];

export const QUICK_SCENARIOS = [
  { label: '互联网面试', query: '明天去互联网公司面试，想要精神但别太死板的搭配' },
  { label: '周末咖啡厅', query: '周末去咖啡厅和朋友拍照，想要松弛复古氛围' },
  { label: '约会温柔风', query: '周末约会，想要温柔有气质的韩系燕麦风穿搭' },
];

export const REFINE_CHIPS = [
  '把裤子换成黑色阔腿裤',
  '预算降到 200 元以内',
  '换一双更休闲的鞋',
];

export const SCAN_STEPS = ['图片校验', '智能抠图', '特征提取', '属性结构化', '人工复核'];

export const SCAN_SAMPLES = [
  {
    id: 'smp-1',
    shortLabel: '美拉德麂皮夹克',
    sourceLabel: '实物杂乱背景图',
    sourceType: 'photo',
    svgType: 'suede_jacket',
    name: '美拉德焦糖翻毛麂皮夹克',
    category: 'outerwear',
    color: '焦糖棕',
    colorHex: '#8A5230',
    seasons: ['秋', '冬'],
    styleTags: ['美拉德复古', '工装休闲'],
  },
  {
    id: 'smp-2',
    shortLabel: '条纹海魂衫',
    sourceLabel: '淘宝订单截图',
    sourceType: 'screenshot',
    svgType: 'striped_shirt',
    name: '法式复古条纹海魂衫长袖',
    category: 'top',
    color: '牛仔蓝',
    colorHex: '#3B5372',
    seasons: ['春', '秋'],
    styleTags: ['法式松弛', 'Clean Fit', '百搭'],
  },
  {
    id: 'smp-3',
    shortLabel: '雾霾蓝阔腿裤',
    sourceLabel: '实物杂乱背景图',
    sourceType: 'photo',
    svgType: 'trousers',
    name: '雾霾蓝高腰垂感阔腿裤',
    category: 'bottom',
    color: '雾霾蓝',
    colorHex: '#6F869C',
    seasons: ['春', '夏', '秋'],
    styleTags: ['极简通勤', '温柔韩系'],
  },
];

/** 一图多件内置演示：模拟「整套穿搭照」被自动拆分为上衣 / 下装 / 鞋履 */
export const SCAN_OUTFIT_SAMPLE = {
  id: 'smp-outfit',
  shortLabel: '整套穿搭（多件）',
  sourceLabel: '一图自动拆分',
  sourceType: 'photo',
  pieces: [
    {
      svgType: 'striped_shirt',
      name: '法式复古条纹海魂衫长袖',
      category: 'top',
      color: '牛仔蓝',
      colorHex: '#3B5372',
      seasons: ['春', '秋'],
      styleTags: ['法式松弛', 'Clean Fit'],
      price: 169,
    },
    {
      svgType: 'trousers',
      name: '雾霾蓝高腰垂感阔腿裤',
      category: 'bottom',
      color: '雾霾蓝',
      colorHex: '#6F869C',
      seasons: ['春', '夏', '秋'],
      styleTags: ['极简通勤', '温柔韩系'],
      price: 259,
    },
    {
      svgType: 'loafers',
      name: '复古焦糖棕乐福鞋',
      category: 'shoes',
      color: '焦糖棕',
      colorHex: '#8A5230',
      seasons: ['春', '秋', '冬'],
      styleTags: ['极简通勤', '美拉德复古'],
      price: 399,
    },
  ],
};

export const INSPIRATION_PRESETS = [
  {
    id: 'insp-1',
    sourceTag: '小红书高赞街拍 · 韩系通勤',
    title: '首尔秋日 · 短风衣松弛通勤 Look',
    subtitle: '风衣叠穿白T + 直筒牛仔 + 焦糖乐福鞋',
    defaultQuery: '帮我找图中这件风衣的相似款，预算 300 元以内，先看看我的衣橱里有没有',
  },
  {
    id: 'insp-2',
    sourceTag: '抖音复古穿搭 · 美拉德氛围',
    title: '秋日咖啡馆 · 美拉德复古学院风',
    subtitle: '麂皮工装夹克 + 条纹打底 + 黑色阔腿裤 + 德训鞋',
    defaultQuery: '帮我拆解这套美拉德穿搭，预算 300 元以内，优先复用我的衣橱单品',
  },
];

export const AI_PROVIDER_PRESETS = [
  {
    id: 'openai-relay',
    label: 'OpenAI 兼容中转站 (New API / Miau)',
    baseUrl: 'https://api.openai.com/v1',
    visionModel: 'gpt-4o',
    chatModel: 'gpt-4o-mini',
    imageModel: 'gpt-image-1',
  },
  {
    id: 'dashscope',
    label: '通义千问 (DashScope)',
    baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1',
    visionModel: 'qwen-vl-max',
    chatModel: 'qwen-plus',
    imageModel: 'wanx2.1-t2i-turbo',
  },
  {
    id: 'zhipu',
    label: '智谱 AI (GLM-4V)',
    baseUrl: 'https://open.bigmodel.cn/api/paas/v4',
    visionModel: 'glm-4v-plus',
    chatModel: 'glm-4-flash',
    imageModel: 'cogview-3-flash',
  },
  {
    id: 'openai',
    label: 'OpenAI 官方',
    baseUrl: 'https://api.openai.com/v1',
    visionModel: 'gpt-4o',
    chatModel: 'gpt-4o-mini',
    imageModel: 'gpt-image-1',
  },
  {
    id: 'gemini',
    label: 'Google Gemini (兼容协议)',
    baseUrl: 'https://generativelanguage.googleapis.com/v1beta/openai',
    visionModel: 'gemini-2.5-flash',
    chatModel: 'gemini-2.5-flash',
    imageModel: 'gpt-image-1',
  },
  {
    id: 'deepseek',
    label: 'DeepSeek 官方',
    baseUrl: 'https://api.deepseek.com/v1',
    visionModel: 'deepseek-flash',
    chatModel: 'deepseek-chat',
    imageModel: 'gpt-image-1',
  },
];

export function categoryLabel(key: string): string {
  return CATEGORY_OPTIONS.find((c) => c.key === key)?.label || key;
}

export function categoryBarColor(key: string): string {
  return CATEGORY_OPTIONS.find((c) => c.key === key)?.barColor || '#C7B299';
}

export function platformBadgeClass(platform: string): string {
  if (platform === 'taobao') return 'bg-[#FFF3ED] text-[#FF5000] border border-[#FF5000]/20';
  if (platform === 'jd') return 'bg-[#FEF0F0] text-[#E1251B] border border-[#E1251B]/20';
  return 'bg-[#F5F5F5] text-black border border-black/10';
}
