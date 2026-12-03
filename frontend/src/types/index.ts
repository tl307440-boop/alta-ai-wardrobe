export interface ApiResult<T> {
  code: number;
  message: string;
  data: T;
  timestamp: number;
}

export interface UserInfo {
  id: number;
  username: string;
  nickname: string;
  avatarUrl?: string;
  email?: string;
  wardrobeCount: number;
  historyCount: number;
  favoriteCount: number;
}

export interface AuthResponse {
  token: string;
  expiresIn: number;
  userInfo: UserInfo;
}

export interface WardrobeItem {
  id: number;
  userId?: number;
  name: string;
  category: string;
  subCategory?: string;
  color: string;
  colorHex: string;
  seasons: string[];
  thickness?: number;
  styleTags: string[];
  material?: string;
  svgType?: string;
  originalImageUrl?: string;
  processedImageUrl?: string;
  sourceType?: string;
  isManuallyCorrected?: boolean;
  price?: number | null;
  costPerWear?: number | null;
  wearCount: number;
  lastWornDate?: string;
  remark?: string;
  createdAt?: string;
}

export interface CategoryStatItem {
  key: string;
  label: string;
  count: number;
  percent: number;
}

export interface StyleAffinityItem {
  name: string;
  score: number;
}

export interface ColorStatItem {
  color: string;
  hex: string;
  count: number;
  percent: number;
}

export interface ColorPairItem {
  colorA: string;
  hexA: string;
  colorB: string;
  hexB: string;
  count: number;
}

export interface MirrorPieceItem {
  id: number;
  name: string;
  category: string;
  color: string;
  colorHex: string;
  wearCount: number;
  price?: number | null;
  costPerWear?: number | null;
  imageUrl?: string | null;
  svgType?: string | null;
}

export interface PreferenceAnalytics {
  defaultCity: string;
  favoriteStyles: string[];
  favoriteColors: string[];
  dislikedColors: string[];
  preferredScenes: string[];
  budgetLimit: number;
  bodyShape?: string;
  colorSeason?: string;
  heightCm?: number;
  bodyShapeAdvice?: string;
  colorSeasonAdvice?: string;
  seasonRecommendedColors?: string[];
  styleWeights: Record<string, number>;
  categoryStats: CategoryStatItem[];
  styleAffinity: StyleAffinityItem[];
  colorStats: ColorStatItem[];
  colorPairFingerprints?: ColorPairItem[];
  coreStaples?: MirrorPieceItem[];
  neglectedPieces?: MirrorPieceItem[];
  idleRate: number;
  totalWardrobeValue?: number;
  avgCostPerWear?: number | null;
  pricedItemCount?: number;
  bestValueItemName?: string | null;
  bestValueCpw?: number | null;
  highestCpwItemName?: string | null;
  highestCpw?: number | null;
}

export interface AiProviderProfile {
  providerName: string;
  baseUrl: string;
  hasApiKey: boolean;
  apiKeyMasked: string;
  chatModel: string;
  visionModel: string;
  imageModel?: string;
}

export interface AiModelConfig {
  providerName: string;
  baseUrl: string;
  hasApiKey: boolean;
  apiKeyMasked: string;
  visionModel: string;
  visionBaseUrl?: string;
  hasVisionApiKey?: boolean;
  visionApiKeyMasked?: string;
  visionKeyReusesMain?: boolean;
  visionKeyReusesImage?: boolean;
  visionReady?: boolean;
  chatModel: string;
  imageModel?: string;
  imageBaseUrl?: string;
  hasImageApiKey?: boolean;
  imageApiKeyMasked?: string;
  imageKeyReusesMain?: boolean;
  imageKeyReusesVision?: boolean;
  imageReady?: boolean;
  imageUnsupportedOnMain?: boolean;
  modelReferenceUrl?: string | null;
  enabled: boolean;
  serverDefaultAvailable: boolean;
  vtonEnabled?: boolean;
  vtonProvider?: string;
  vtonModel?: string;
  hasVtonApiKey?: boolean;
  vtonApiKeyMasked?: string;
  vtonKeyReusesMain?: boolean;
  vtonPublicBaseUrl?: string | null;
  providerProfiles?: Record<string, AiProviderProfile>;
  updatedAt?: string;
}

export interface AiChannelTestResult {
  channel: string;
  label: string;
  endpoint: string;
  model: string;
  success: boolean;
  skipped: boolean;
  latencyMs: number;
  message: string;
}

export interface AiTestResult {
  success: boolean;
  latencyMs: number;
  modelReply?: string;
  message: string;
  channels?: AiChannelTestResult[];
}

export interface WeatherInfo {
  city: string;
  temp: number;
  apparentTemp?: number;
  humidity?: number;
  windSpeed?: number;
  condition: string;
  icon: string;
  tip: string;
  seasonHint?: string;
  source?: string;
  updatedAt?: string;
  live?: boolean;
}

export interface ProductItem {
  id: number;
  title: string;
  category: string;
  color: string;
  colorHex: string;
  svgType?: string;
  styleTags: string[];
  price: number;
  platform: string;
  platformLabel: string;
  imageUrl?: string;
  productUrl: string;
  description: string;
}

export interface MissingSlot {
  category: string;
  name: string;
  color: string;
  colorHex: string;
  svgType?: string;
  keywords?: string;
  reason?: string;
}

export interface PlanSlot {
  slotKey: string;
  slotLabel: string;
  missing: boolean;
  anchor: boolean;
  item: WardrobeItem;
}

export interface CollageNode {
  nodeKey: string;
  slotKey: string;
  itemId: number;
  x: number;
  y: number;
  scale: number;
  rotation: number;
  zIndex: number;
  flipX?: boolean;
  customName?: string;
  customImageUrl?: string;
  customSvgType?: string;
  customColorHex?: string;
  labelText?: string;
}

export interface VisualPieceFeature {
  slotKey: string;
  slotLabel: string;
  itemId?: number;
  name: string;
  imageUrl?: string;
  colorHex?: string;
  svgType?: string;
  zhSummary: string;
  enPrompt: string;
  visualGrounded: boolean;
  vtonApplied?: boolean;
  vtonStatus?: 'applied' | 'missing' | 'text_reference' | 'not_applied' | string;
  vtonStatusNote?: string | null;
}

export interface TryOnVisualReport {
  usedRealVlm: boolean;
  referencedGarmentCount: number;
  usedGarmentImagesInGen: boolean;
  engineType?: 'dashscope_vton' | 'general_image' | 'editorial_fallback' | string;
  vtonFallbackReason?: string | null;
  overallPalette: string;
  bodyProfile: string;
  sceneLabel: string;
  pieces: VisualPieceFeature[];
  qualityCheckExecuted?: boolean;
  qualityCheckPassed?: boolean;
  qualityScore?: number;
  qualityRetryCount?: number;
  qualitySummary?: string | null;
  qualityIssues?: string[];
  qualityMissingSlots?: string[];
}

export interface TryOnResult {
  planId: number;
  previewImageUrl: string;
  usedRealImageModel: boolean;
  usedReferencePhoto: boolean;
  modelUsed?: string;
  endpointUsed?: string;
  promptUsed: string;
  notice?: string;
  visualReport?: TryOnVisualReport | null;
}

export interface TryOnJob {
  id: number;
  planId: number;
  planThemeTitle?: string | null;
  status: 'QUEUED' | 'PROCESSING' | 'SUCCEEDED' | 'FAILED';
  stylePreset: string;
  generationMode: string;
  useReferencePhoto: boolean;
  usedRealImageModel: boolean;
  usedReferencePhoto: boolean;
  modelUsed?: string | null;
  endpointUsed?: string | null;
  promptUsed?: string | null;
  previewImageUrl?: string | null;
  notice?: string | null;
  errorMessage?: string | null;
  visualReport?: TryOnVisualReport | null;
  createdAt?: string;
  updatedAt?: string;
}

export interface OutfitPlanVo {
  id: number;
  themeTitle: string;
  triggerType: string;
  sceneTag: string;
  weatherSnapshot?: WeatherInfo;
  userQuery?: string;
  inspirationImageUrl?: string | null;
  slots: PlanSlot[];
  missingItems: MissingSlot[];
  recommendedProducts: ProductItem[];
  aiReasoning: string;
  matchScore: number;
  collageLayout?: CollageNode[];
  tryOnImageUrl?: string | null;
  favorite: boolean;
  usedRealLlm: boolean;
  usedVisualReview?: boolean;
  createdAt?: string;
}

export interface ReferencePieceInput {
  name?: string;
  category?: string;
  subCategory?: string;
  color?: string;
  colorHex?: string;
  matchedWardrobeItemId?: number | null;
}

export interface RemixItemInput {
  existingWardrobeItemId?: number;
  name?: string;
  category?: string;
  subCategory?: string;
  color?: string;
  colorHex?: string;
  seasons?: string[];
  styleTags?: string[];
  material?: string;
  svgType?: string;
  processedImageUrl?: string;
  originalImageUrl?: string;
  searchKeywords?: string;
  remark?: string;
}

export interface CreateRemixPlanPayload {
  themeTitle?: string;
  sceneTag?: string;
  sourceLabel?: string;
  sourceImageUrl?: string;
  aiReasoning?: string;
  items: RemixItemInput[];
}

export interface SuggestedSwap {
  itemId: number;
  itemName: string;
  category: string;
  reason: string;
}

export interface OutfitCritiqueResult {
  overallScore: number;
  colorScore: number;
  proportionScore: number;
  sceneScore: number;
  headline: string;
  highlights: string[];
  improvements: string[];
  suggestedSwap?: SuggestedSwap | null;
  usedRealVlm: boolean;
  modelUsed?: string;
  notice?: string;
}

export interface HistoryRecord {
  id: number;
  planId?: number;
  themeTitle: string;
  wearDate: string;
  sceneTag: string;
  weatherInfo: string;
  weatherTemp: number;
  weatherIcon: string;
  itemIds: number[];
  items: WardrobeItem[];
  palette: string[];
  aiReasoning: string;
  ootdPhotoUrl?: string | null;
  feedbackScore: number;
  notes: string;
}

export interface ItemDetailResponse {
  item: WardrobeItem;
  relatedHistory: HistoryRecord[];
}

export interface ItemRecognitionResult {
  clothing: boolean;
  name: string;
  category: string;
  subCategory?: string;
  color: string;
  colorHex: string;
  seasons: string[];
  thickness: number;
  styleTags: string[];
  material?: string;
  svgType?: string;
  originalImageUrl: string;
  processedImageUrl: string;
  cutoutFallback: boolean;
  aiRawResult?: string;
  confidence: number;
  usedRealLlm: boolean;
  notice?: string;
}

/** Fractions of the source image (0..1), origin = top-left. */
export interface BoundingBox {
  x: number;
  y: number;
  w: number;
  h: number;
}

export interface DetectedItem {
  name: string;
  category: string;
  subCategory?: string;
  color: string;
  colorHex: string;
  seasons: string[];
  thickness?: number;
  styleTags: string[];
  material?: string;
  svgType: string;
  bbox: BoundingBox | null;
  similarWardrobeName: string | null;
  similarity: number;
  aiRawResult?: string;
}

export interface ItemsDetectionResult {
  originalImageUrl: string | null;
  items: DetectedItem[];
  usedRealLlm: boolean;
  notice?: string;
}

export interface StoredItemImage {
  originalImageUrl: string;
  processedImageUrl: string;
  cutoutFallback: boolean;
}

export interface FlatLayReconstructResult {
  studioImageUrl: string;
  whiteBgImageUrl: string;
  transparentCutout: boolean;
  engineUsed: string;
  notice?: string;
}

export interface CustomStudioModel {
  id: string;
  filename: string;
  archetype: string;
  label: string;
  shortTag: string;
  gender: 'female' | 'male' | string;
  faceVibe: string;
  fitFor: string;
  imageUrl: string;
  engineUsed?: string;
}

export interface ExternalSearchLink {
  platform: 'taobao' | 'jd' | '1688' | 'pdd' | 'xhs' | string;
  label: string;
  url: string;
  badgeColor: string;
  hint?: string;
}

export interface InspirationItemMatch {
  slotLabel: string;
  name: string;
  category: string;
  color: string;
  colorHex: string;
  svgType?: string;
  styleTags: string[];
  keywords?: string;
  searchQuery?: string;
  matchSource?: 'wardrobe' | 'catalog' | 'external_fallback' | string;
  bbox?: BoundingBox | null;
  posX: number;
  posY: number;
  matchedWardrobe: WardrobeItem | null;
  similarity: number;
  products: ProductItem[];
  externalLinks?: ExternalSearchLink[];
}

export interface InspirationAnalyzeResult {
  overallStyle: string;
  inspirationImageUrl?: string;
  items: InspirationItemMatch[];
  usedRealLlm: boolean;
  notice?: string;
}

export interface InspoSimilarProduct {
  id: string;
  brand: string;
  title: string;
  price: number;
  originalPrice?: number | null;
  platform: 'taobao' | 'jd' | 'tmall' | string;
  platformLabel: string;
  imageUrl?: string;
  svgType?: string;
  colorHex?: string;
  buyUrl: string;
  taobaoUrl: string;
  jdUrl: string;
}

export interface InspoLookPiece {
  id: string;
  brand: string;
  name: string;
  category: string;
  slotLabel: string;
  color: string;
  colorHex: string;
  price: number;
  imageUrl?: string;
  svgType?: string;
  taobaoUrl: string;
  jdUrl: string;
  similarItems: InspoSimilarProduct[];
  bbox?: BoundingBox | null;
  cutoutFile?: File | null;
  cropFile?: File | null;
}

export interface InspoLook {
  id: string;
  creatorName: string;
  creatorHandle: string;
  city: string;
  gender: 'womens' | 'mens';
  title: string;
  styleTag: string;
  seasonTag: string;
  viewsText: string;
  viewsCount: number;
  rank: number;
  likesCount: number;
  commentsCount: number;
  restylesCount: number;
  liked: boolean;
  matchScore?: number;
  matchReason?: string;
  modelImageUrl: string;
  fallbackSvgType: string;
  styleTags: string[];
  pieces: InspoLookPiece[];
  sampleComments: string[];
}

export interface InspoBanner {
  id: string;
  eyebrow: string;
  title: string;
  subtitle: string;
  ctaLabel: string;
  brandFilter: string;
  bgStyle: string;
  textTone: 'dark' | 'light';
  imageUrl: string;
}

export interface InspoBrandCollection {
  id: string;
  name: string;
  cnName: string;
  origin: string;
  tagline: string;
  priceBand: string;
  taobaoFlagshipUrl: string;
  jdFlagshipUrl: string;
  lookIds: string[];
  coverImageUrl: string;
}

export interface InspoFeedResponse {
  banners: InspoBanner[];
  looks: InspoLook[];
  brands: InspoBrandCollection[];
  likedCount: number;
}

export interface InspoLikeToggle {
  lookId: string;
  liked: boolean;
  likesCount: number;
}

export interface CommunityWornItem {
  id: string;
  name: string;
  category: string;
  subCategory?: string;
  slotLabel: string;
  color: string;
  colorHex: string;
  size?: string;
  price?: number;
  brand?: string;
  imageUrl?: string;
  svgType?: string;
  bbox?: BoundingBox | null;
  matchedWardrobeItemId?: number | null;
  matchedWardrobeName?: string | null;
  similarity?: number;
  externalLinks?: ExternalSearchLink[];
}

export interface CommunityComment {
  id: number;
  postId: number;
  userId: number;
  authorName: string;
  content: string;
  canDelete: boolean;
  createdAt: string;
}

export interface CommunityPostSummary {
  id: number;
  userId?: number | null;
  authorName: string;
  authorAvatar?: string | null;
  sourceType: 'ootd_photo' | 'flatlay' | 'tryon' | 'seed' | 'xhs_sync' | string;
  title: string;
  caption?: string;
  coverImageUrl: string;
  gender: 'womens' | 'mens' | 'unisex' | string;
  heightCm?: number | null;
  weightKg?: number | null;
  bodyShape?: string | null;
  colorSeason?: string | null;
  city?: string | null;
  weatherTemp?: number | null;
  sceneTag?: string | null;
  budgetTotal?: number | null;
  hashtags: string[];
  wornItems: CommunityWornItem[];
  likesCount: number;
  commentsCount: number;
  restylesCount: number;
  liked: boolean;
  canDelete: boolean;
  heightDiffCm?: number | null;
  matchHint?: string | null;
  sourcePlatform?: string;
  externalNoteId?: string | null;
  sourceUrl?: string | null;
  imageWidth?: number | null;
  imageHeight?: number | null;
  syncedAt?: string | null;
  breakdownReady?: boolean;
  createdAt: string;
}

export interface CommunityPostDetail extends CommunityPostSummary {
  comments: CommunityComment[];
  relatedPosts: CommunityPostSummary[];
  xhsMoreUrl: string;
}

export interface CommunityFeedResponse {
  posts: CommunityPostSummary[];
  total: number;
  likedCount: number;
  usingSeedFallback?: boolean;
  syncedCount?: number;
  lastSyncedAt?: string | null;
  xhsMoreUrl: string;
}

export interface CommunityIngestItemPayload {
  externalNoteId?: string;
  sourcePlatform?: string;
  sourceUrl?: string;
  title: string;
  caption?: string;
  authorName?: string;
  authorAvatarUrl?: string;
  coverImageUrl?: string;
  imageBase64?: string;
  imageWidth?: number;
  imageHeight?: number;
  likesCount?: number;
  hashtags?: string[];
  sceneTag?: string;
  heightCm?: number;
  city?: string;
}

export interface CommunityBatchIngestPayload {
  items: CommunityIngestItemPayload[];
  batchTag?: string;
  sourcePlatform?: string;
}

export interface CommunityBatchIngestResult {
  inserted: number;
  updated: number;
  skipped: number;
  failed: number;
  errors: string[];
  posts: CommunityPostSummary[];
  lastSyncedAt?: string | null;
}

export interface CommunitySyncStatus {
  syncedCount: number;
  realPhotoCount: number;
  flatlayCount: number;
  usingSeedFallback: boolean;
  lastSyncedAt?: string | null;
  recentTags: string[];
}

export interface CommunityBreakdownResult {
  postId: number;
  wornItems: CommunityWornItem[];
  usedRealLlm: boolean;
  cached: boolean;
  notice?: string;
}

export interface CommunityFacetOption {
  key: string;
  label: string;
  count: number;
}

export interface CommunityFilters {
  heights: CommunityFacetOption[];
  bodyShapes: CommunityFacetOption[];
  scenes: CommunityFacetOption[];
  sourceTypes: CommunityFacetOption[];
  userHeightCm?: number | null;
  userBodyShape?: string | null;
  userColorSeason?: string | null;
  userCity?: string | null;
}

export interface CommunityCreatePayload {
  title: string;
  caption?: string;
  sourceType?: string;
  coverImageUrl?: string;
  planId?: number;
  historyId?: number;
  gender?: string;
  heightCm?: number;
  weightKg?: number;
  bodyShape?: string;
  colorSeason?: string;
  city?: string;
  weatherTemp?: number;
  sceneTag?: string;
  budgetTotal?: number;
  hashtags?: string[];
  wornItems?: CommunityWornItem[];
}

export interface FormulaSlot {
  slotLabel: string;
  category: string;
  itemTitle: string;
  color: string;
  colorHex: string;
  svgType: string;
  owned: boolean;
  matchedItem?: WardrobeItem | null;
  searchQuery: string;
  externalLinks: ExternalSearchLink[];
}

export interface OutfitFormula {
  id: string;
  title: string;
  subtitle: string;
  tempMin: number;
  tempMax: number;
  tempLabel: string;
  sceneTag: string;
  bodyTip: string;
  ownedCount: number;
  totalCount: number;
  coveragePct: number;
  slots: FormulaSlot[];
  restyleQuery: string;
  xhsMoreUrl: string;
}

export interface CommunityLikeToggle {
  postId: number;
  liked: boolean;
  likesCount: number;
}

export interface CommunityRestyleResult {
  postId: number;
  restylesCount: number;
  promptQuery: string;
  styleTags: string[];
  coverImageUrl?: string;
  referencePieces?: CommunityWornItem[];
}

export interface AiAsyncJob<T = any> {
  id: number;
  jobType: 'FLATLAY_RECONSTRUCT' | 'CUSTOM_MODEL_GEN' | string;
  status: 'QUEUED' | 'PROCESSING' | 'SUCCEEDED' | 'FAILED';
  title?: string | null;
  clientRefKey?: string | null;
  stageLabel?: string | null;
  progressHint?: number;
  result?: T | null;
  errorMessage?: string | null;
  createdAt?: string;
  updatedAt?: string;
}
